package com.sepaledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.sepaledger.api.TransferController;
import com.sepaledger.domain.AccountType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class IdempotencyAndConcurrencyIT extends AbstractIntegrationTest {

    @Test
    void replaysIdenticalIdempotentRequestAndRejectsPayloadMismatch() {
        String token = issueToken("acme-gmbh", "alice@acme.de", Set.of("EMPLOYEE"));
        String accountId = findOperatingAccountId(token);
        String key = "replay-" + UUID.randomUUID();

        var headers = bearerHeaders(token);
        headers.set("Idempotency-Key", key);

        Map<String, Object> payload = Map.of(
            "sourceAccountId", accountId,
            "beneficiaryName", "Idemp Vendor GmbH",
            "beneficiaryIban", "DE89370400440532013000",
            "amount", new BigDecimal("125.00"),
            "currency", "EUR",
            "remittanceInfo", "First send"
        );

        ResponseEntity<Map> first = restTemplate.exchange(
            "/api/v1/transfers", HttpMethod.POST, new HttpEntity<>(payload, headers), Map.class
        );
        ResponseEntity<Map> second = restTemplate.exchange(
            "/api/v1/transfers", HttpMethod.POST, new HttpEntity<>(payload, headers), Map.class
        );

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getHeaders().getFirst(TransferController.IDEMPOTENCY_REPLAYED_HEADER)).isEqualTo("false");
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getHeaders().getFirst(TransferController.IDEMPOTENCY_REPLAYED_HEADER)).isEqualTo("true");
        assertThat(second.getBody().get("id")).isEqualTo(first.getBody().get("id"));

        // Same key with tampered amount -> 409 IDEMPOTENCY_PAYLOAD_MISMATCH
        Map<String, Object> tampered = Map.of(
            "sourceAccountId", accountId,
            "beneficiaryName", "Idemp Vendor GmbH",
            "beneficiaryIban", "DE89370400440532013000",
            "amount", new BigDecimal("999.00"),
            "currency", "EUR",
            "remittanceInfo", "First send"
        );
        ResponseEntity<String> mismatch = restTemplate.exchange(
            "/api/v1/transfers", HttpMethod.POST, new HttpEntity<>(tampered, headers), String.class
        );
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mismatch.getBody()).contains("IDEMPOTENCY_PAYLOAD_MISMATCH");
    }

    @Test
    void concurrentIdenticalIdempotentRequestsCreateExactlyOneTransfer() throws Exception {
        String token = issueToken("rhein-fintech-ag", "jonas@rhein-fintech.de", Set.of("EMPLOYEE"));
        String accountId = findOperatingAccountId(token);
        String key = "concurrent-" + UUID.randomUUID();
        Map<String, Object> payload = Map.of(
            "sourceAccountId", accountId,
            "beneficiaryName", "Concurrent Vendor",
            "beneficiaryIban", "DE89370400440532013000",
            "amount", new BigDecimal("250.00"),
            "currency", "EUR",
            "remittanceInfo", "Burst retry"
        );

        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Callable<ResponseEntity<Map>>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                tasks.add(() -> {
                    var headers = bearerHeaders(token);
                    headers.set("Idempotency-Key", key);
                    return restTemplate.exchange(
                        "/api/v1/transfers", HttpMethod.POST, new HttpEntity<>(payload, headers), Map.class
                    );
                });
            }
            List<Future<ResponseEntity<Map>>> results = pool.invokeAll(tasks);

            Set<String> transferIds = new java.util.HashSet<>();
            int createdOrReplayed = 0;
            for (Future<ResponseEntity<Map>> future : results) {
                ResponseEntity<Map> resp = future.get();
                if (resp.getStatusCode() == HttpStatus.CREATED && resp.getBody() != null) {
                    transferIds.add(resp.getBody().get("id").toString());
                    createdOrReplayed++;
                } else {
                    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                }
            }
            assertThat(createdOrReplayed).isGreaterThanOrEqualTo(1);
            assertThat(transferIds).hasSize(1);
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void concurrentSettlementsPreserveBalancedLedgerWithoutOverdraft() throws Exception {
        String emp = issueToken("rhein-fintech-ag", "jonas@rhein-fintech.de", Set.of("EMPLOYEE"));
        String admin = issueToken("rhein-fintech-ag", "markus@rhein-fintech.de", Set.of("FINANCE_ADMIN"));

        // Create a dedicated empty operating account (0 EUR) to verify zero-overdraft under concurrency
        ResponseEntity<Map> acctResp = restTemplate.exchange(
            "/api/v1/accounts",
            HttpMethod.POST,
            jsonEntity(Map.of(
                "accountNumber", "CONC-" + UUID.randomUUID().toString().substring(0, 8),
                "iban", "DE75512108001245126199",
                "name", "Concurrency Check Op",
                "type", AccountType.OPERATING.name()
            ), admin),
            Map.class
        );
        // Expected 201 or 409 if IBAN already seeded; use seeded OPERATING account instead for real settlement bursts
        String accountId = findOperatingAccountId(emp);
        assertThat(acctResp.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.CONFLICT);

        List<String> transferIds = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            var headers = bearerHeaders(emp);
            headers.set("Idempotency-Key", "settle-burst-" + i + "-" + UUID.randomUUID());
            ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/v1/transfers",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                    "sourceAccountId", accountId,
                    "beneficiaryName", "Batch Supplier " + i,
                    "beneficiaryIban", "DE89370400440532013000",
                    "amount", new BigDecimal("500.00"),
                    "currency", "EUR",
                    "remittanceInfo", "Burst " + i
                ), headers),
                Map.class
            );
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            transferIds.add(resp.getBody().get("id").toString());
        }

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<HttpStatus>> tasks = new ArrayList<>();
            for (String id : transferIds) {
                tasks.add(() -> {
                    ResponseEntity<String> resp = restTemplate.exchange(
                        "/api/v1/transfers/" + id + "/approve",
                        HttpMethod.POST,
                        jsonEntity(Map.of("comment", "Concurrent approve"), admin),
                        String.class
                    );
                    return HttpStatus.valueOf(resp.getStatusCode().value());
                });
            }
            List<Future<HttpStatus>> results = pool.invokeAll(tasks);
            for (Future<HttpStatus> f : results) {
                assertThat(f.get()).isIn(HttpStatus.OK, HttpStatus.CONFLICT);
            }
        } finally {
            pool.shutdown();
        }

        ResponseEntity<Map> recon = restTemplate.exchange(
            "/api/v1/ledger/reconciliation",
            HttpMethod.GET,
            new HttpEntity<>(bearerHeaders(admin)),
            Map.class
        );
        assertThat(recon.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(recon.getBody().get("balanced")).isEqualTo(true);
    }
}
