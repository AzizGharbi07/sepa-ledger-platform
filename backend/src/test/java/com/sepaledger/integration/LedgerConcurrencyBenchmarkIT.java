package com.sepaledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.sepaledger.api.TransferController;
import com.sepaledger.domain.OutboxStatus;
import com.sepaledger.repository.AuditLogRepository;
import com.sepaledger.repository.OutboxEventRepository;
import com.sepaledger.service.DemoDataSeeder;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Automated concurrency, idempotency, and double-entry invariant benchmark executed in CI
 * against real PostgreSQL 16, Redis 7, and Apache Kafka Testcontainers.
 */
class LedgerConcurrencyBenchmarkIT extends AbstractIntegrationTest {

    private static final int UNIQUE_TRANSFERS = 50;
    private static final int CONCURRENCY = 8;

    @Autowired
    private OutboxEventRepository outboxEventRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    void benchmarkConcurrentSubmissionsSettlementsAndInvariant() throws Exception {
        String empToken = issueToken("rhein-fintech-ag", "jonas@rhein-fintech.de", Set.of("EMPLOYEE"));
        String adminToken = issueToken("rhein-fintech-ag", "markus@rhein-fintech.de", Set.of("FINANCE_ADMIN"));
        String accountId = findOperatingAccountId(empToken);

        List<String> keys = new ArrayList<>(UNIQUE_TRANSFERS);
        List<Map<String, Object>> payloads = new ArrayList<>(UNIQUE_TRANSFERS);
        for (int i = 0; i < UNIQUE_TRANSFERS; i++) {
            keys.add("bench-" + i + "-" + UUID.randomUUID());
            payloads.add(Map.of(
                "sourceAccountId", accountId,
                "beneficiaryName", "Bench Supplier " + i,
                "beneficiaryIban", "DE89370400440532013000",
                "amount", new BigDecimal("100.00"),
                "currency", "EUR",
                "remittanceInfo", "Bench-" + i
            ));
        }

        // Phase 1: submit 50 unique transfers sequentially to prime Redis cache, measuring latency
        List<Long> createLatenciesMs = Collections.synchronizedList(new ArrayList<>());
        List<String> transferIds = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);

        long submitStartNs = System.nanoTime();
        try {
            List<Callable<Void>> initialTasks = new ArrayList<>();
            for (int i = 0; i < UNIQUE_TRANSFERS; i++) {
                final int idx = i;
                initialTasks.add(() -> {
                    long t0 = System.nanoTime();
                    var headers = bearerHeaders(empToken);
                    headers.set(TransferController.IDEMPOTENCY_KEY_HEADER, keys.get(idx));
                    ResponseEntity<Map> resp = restTemplate.exchange(
                        "/api/v1/transfers", HttpMethod.POST, new HttpEntity<>(payloads.get(idx), headers), Map.class
                    );
                    createLatenciesMs.add((System.nanoTime() - t0) / 1_000_000L);
                    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                    transferIds.add(resp.getBody().get("id").toString());
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(initialTasks)) {
                f.get();
            }

            // Phase 2: replay all 50 requests concurrently to measure Redis idempotency throughput
            AtomicInteger replayedCount = new AtomicInteger();
            List<Long> replayLatenciesMs = Collections.synchronizedList(new ArrayList<>());
            long replayStartNs = System.nanoTime();
            List<Callable<Void>> replayTasks = new ArrayList<>();
            for (int i = 0; i < UNIQUE_TRANSFERS; i++) {
                final int idx = i;
                replayTasks.add(() -> {
                    long t0 = System.nanoTime();
                    var headers = bearerHeaders(empToken);
                    headers.set(TransferController.IDEMPOTENCY_KEY_HEADER, keys.get(idx));
                    ResponseEntity<Map> resp = restTemplate.exchange(
                        "/api/v1/transfers", HttpMethod.POST, new HttpEntity<>(payloads.get(idx), headers), Map.class
                    );
                    replayLatenciesMs.add((System.nanoTime() - t0) / 1_000_000L);
                    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                    if ("true".equals(resp.getHeaders().getFirst(TransferController.IDEMPOTENCY_REPLAYED_HEADER))) {
                        replayedCount.incrementAndGet();
                    }
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(replayTasks)) {
                f.get();
            }
            double replayElapsedSec = (System.nanoTime() - replayStartNs) / 1_000_000_000.0;

            // Phase 3: concurrently settle all 50 transfers with optimistic-lock retry on HTTP 409
            AtomicInteger settledCount = new AtomicInteger();
            AtomicInteger optimisticConflicts = new AtomicInteger();
            List<Long> settleLatenciesMs = Collections.synchronizedList(new ArrayList<>());
            long settleStartNs = System.nanoTime();
            List<Callable<Void>> settleTasks = new ArrayList<>();
            for (String transferId : transferIds) {
                settleTasks.add(() -> {
                    long t0 = System.nanoTime();
                    for (int attempt = 0; attempt < 60; attempt++) {
                        ResponseEntity<Map> resp = restTemplate.exchange(
                            "/api/v1/transfers/" + transferId + "/approve",
                            HttpMethod.POST,
                            jsonEntity(Map.of("comment", "Benchmark release"), adminToken),
                            Map.class
                        );
                        if (resp.getStatusCode() == HttpStatus.OK) {
                            settledCount.incrementAndGet();
                            break;
                        }
                        if (resp.getStatusCode() == HttpStatus.CONFLICT) {
                            optimisticConflicts.incrementAndGet();
                            Thread.sleep(ThreadLocalRandom.current().nextLong(5L, 40L));
                        } else {
                            throw new AssertionError("Unexpected status " + resp.getStatusCode());
                        }
                    }
                    settleLatenciesMs.add((System.nanoTime() - t0) / 1_000_000L);
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(settleTasks)) {
                f.get();
            }
            double settleElapsedSec = (System.nanoTime() - settleStartNs) / 1_000_000_000.0;
            double submitElapsedSec = (System.nanoTime() - submitStartNs) / 1_000_000_000.0;

            // Phase 4: await Outbox -> Kafka -> Audit Log delivery for benchmark transfers
            Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                long pending = outboxEventRepository.countByTenantIdAndStatus(
                    DemoDataSeeder.RHEIN_TENANT_ID, OutboxStatus.PENDING
                );
                assertThat(pending).isZero();
            });

            ResponseEntity<Map> reconResp = restTemplate.exchange(
                "/api/v1/ledger/reconciliation",
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(adminToken)),
                Map.class
            );
            assertThat(reconResp.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(reconResp.getBody().get("balanced")).isEqualTo(true);

            long auditCount = auditLogRepository.findTop100ByTenantIdOrderByCreatedAtDesc(
                DemoDataSeeder.RHEIN_TENANT_ID
            ).size();

            System.out.println("=== SEPA LEDGER BENCHMARK SUMMARY ===");
            System.out.printf("create_transfers=%d threads=%d throughput=%.2f req/s p50=%dms p95=%dms%n",
                UNIQUE_TRANSFERS, CONCURRENCY, UNIQUE_TRANSFERS / Math.max(0.001, submitElapsedSec),
                percentile(createLatenciesMs, 50), percentile(createLatenciesMs, 95));
            System.out.printf("redis_replays=%d/%d throughput=%.2f req/s p50=%dms p95=%dms%n",
                replayedCount.get(), UNIQUE_TRANSFERS, UNIQUE_TRANSFERS / Math.max(0.001, replayElapsedSec),
                percentile(replayLatenciesMs, 50), percentile(replayLatenciesMs, 95));
            System.out.printf("settled=%d/%d optimistic_lock_retries=%d throughput=%.2f tx/s p50=%dms p95=%dms%n",
                settledCount.get(), UNIQUE_TRANSFERS, optimisticConflicts.get(),
                settledCount.get() / Math.max(0.001, settleElapsedSec),
                percentile(settleLatenciesMs, 50), percentile(settleLatenciesMs, 95));
            System.out.printf("ledger_balanced=%s total_debits=%s total_credits=%s recent_audit_rows=%d%n",
                reconResp.getBody().get("balanced"),
                reconResp.getBody().get("totalDebits"),
                reconResp.getBody().get("totalCredits"),
                auditCount);
            System.out.println("=====================================");

            assertThat(replayedCount.get()).isEqualTo(UNIQUE_TRANSFERS);
            assertThat(settledCount.get()).isEqualTo(UNIQUE_TRANSFERS);
        } finally {
            pool.shutdown();
        }
    }

    private long percentile(List<Long> values, int p) {
        if (values.isEmpty()) {
            return 0L;
        }
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int idx = (int) Math.ceil((p / 100.0) * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }
}
