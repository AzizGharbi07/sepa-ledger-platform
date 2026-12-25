package com.sepaledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sepaledger.domain.OutboxEvent;
import com.sepaledger.domain.OutboxStatus;
import com.sepaledger.domain.WebhookDeliveryStatus;
import com.sepaledger.repository.AuditLogRepository;
import com.sepaledger.repository.OutboxEventRepository;
import com.sepaledger.repository.WebhookDeliveryRepository;
import com.sepaledger.service.DemoDataSeeder;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

class SepaEndToEndFlowIT extends AbstractIntegrationTest {

    @Autowired
    private OutboxEventRepository outboxEventRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private WebhookDeliveryRepository webhookDeliveryRepository;
    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void fullDualApprovalSettlementOutboxKafkaAuditAndWebhookFlow() {
        String employeeToken = issueToken("acme-gmbh", "alice@acme.de", Set.of("EMPLOYEE"));
        String managerToken = issueToken("acme-gmbh", "bob@acme.de", Set.of("MANAGER"));
        String financeToken = issueToken("acme-gmbh", "clara@acme.de", Set.of("FINANCE_ADMIN"));

        // 1. Register webhook pointing to our live local receiver sink
        String sinkUrl = "http://localhost:" + port + "/api/v1/webhooks/sink";
        ResponseEntity<Map> webhookResp = restTemplate.exchange(
            "/api/v1/webhooks",
            HttpMethod.POST,
            jsonEntity(Map.of(
                "targetUrl", sinkUrl,
                "signingSecret", "whsec_it_secret_12345",
                "description", "Integration test sink"
            ), financeToken),
            Map.class
        );
        assertThat(webhookResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID endpointId = UUID.fromString(webhookResp.getBody().get("id").toString());

        // 2. Employee creates 2,500 EUR transfer (above Acme's 1,000 EUR dual-approval threshold)
        String operatingAccountId = findOperatingAccountId(employeeToken);
        var createHeaders = bearerHeaders(employeeToken);
        createHeaders.set("Idempotency-Key", "e2e-flow-" + UUID.randomUUID());

        ResponseEntity<Map> createResp = restTemplate.exchange(
            "/api/v1/transfers",
            HttpMethod.POST,
            new HttpEntity<>(Map.of(
                "sourceAccountId", operatingAccountId,
                "beneficiaryName", "Darmstadt Cloud GmbH",
                "beneficiaryIban", "DE89370400440532013000",
                "amount", new BigDecimal("2500.00"),
                "currency", "EUR",
                "remittanceInfo", "Invoice INV-2026-042"
            ), createHeaders),
            Map.class
        );
        assertThat(createResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(createResp.getBody().get("status")).isEqualTo("PENDING_APPROVAL");
        assertThat(createResp.getBody().get("requiredApprovals")).isEqualTo(2);
        String transferId = createResp.getBody().get("id").toString();

        // 3. Manager approves step 1
        ResponseEntity<Map> l1Resp = restTemplate.exchange(
            "/api/v1/transfers/" + transferId + "/approve",
            HttpMethod.POST,
            jsonEntity(Map.of("comment", "L1 ok"), managerToken),
            Map.class
        );
        assertThat(l1Resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(l1Resp.getBody().get("status")).isEqualTo("MANAGER_APPROVED");

        // 4. Finance Admin approves step 2 -> SETTLED into double-entry ledger
        ResponseEntity<Map> l2Resp = restTemplate.exchange(
            "/api/v1/transfers/" + transferId + "/approve",
            HttpMethod.POST,
            jsonEntity(Map.of("comment", "Final release"), financeToken),
            Map.class
        );
        assertThat(l2Resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(l2Resp.getBody().get("status")).isEqualTo("SETTLED");
        assertThat(l2Resp.getBody().get("journalEntryId")).isNotNull();

        // 5. Verify mathematical reconciliation invariant
        ResponseEntity<Map> reconResp = restTemplate.exchange(
            "/api/v1/ledger/reconciliation",
            HttpMethod.GET,
            new HttpEntity<>(bearerHeaders(financeToken)),
            Map.class
        );
        assertThat(reconResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reconResp.getBody().get("balanced")).isEqualTo(true);

        // 6. Wait for Transactional Outbox -> Kafka -> Idempotent Consumer -> Audit Log & HMAC Webhook
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            List<OutboxEvent> settledEvents = outboxEventRepository
                .findTop50ByTenantIdOrderByCreatedAtDesc(DemoDataSeeder.ACME_TENANT_ID).stream()
                .filter(e -> e.getAggregateId().toString().equals(transferId)
                    && "TransferSettled".equals(e.getEventType()))
                .toList();
            assertThat(settledEvents).hasSize(1);
            OutboxEvent settledEvent = settledEvents.get(0);
            assertThat(settledEvent.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);

            var audits = auditLogRepository.findTop100ByTenantIdOrderByCreatedAtDesc(DemoDataSeeder.ACME_TENANT_ID).stream()
                .filter(a -> settledEvent.getId().equals(a.getEventId()))
                .toList();
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).getSummaryMasked())
                .contains("DE89 **** **** **** **30 00")
                .doesNotContain("DE89370400440532013000");

            var deliveries = webhookDeliveryRepository
                .findTop100ByTenantIdOrderByDeliveredAtDesc(DemoDataSeeder.ACME_TENANT_ID).stream()
                .filter(d -> d.getEndpointId().equals(endpointId) && settledEvent.getId().equals(d.getEventId()))
                .toList();
            assertThat(deliveries).hasSize(1);
            assertThat(deliveries.get(0).getStatus()).isEqualTo(WebhookDeliveryStatus.DELIVERED);
            assertThat(deliveries.get(0).getHttpStatus()).isEqualTo(200);
        });

        // 7. Re-publish exact duplicate Kafka event and prove idempotent consumer deduplicates
        OutboxEvent settledEvent = outboxEventRepository
            .findTop50ByTenantIdOrderByCreatedAtDesc(DemoDataSeeder.ACME_TENANT_ID).stream()
            .filter(e -> e.getAggregateId().toString().equals(transferId)
                && "TransferSettled".equals(e.getEventType()))
            .findFirst()
            .orElseThrow();

        kafkaTemplate.send(settledEvent.getTopic(), "dup-key", settledEvent.getPayload());
        Awaitility.await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            long count = auditLogRepository.countByTenantIdAndEventId(DemoDataSeeder.ACME_TENANT_ID, settledEvent.getId());
            assertThat(count).isEqualTo(1L);
        });
    }

    @Test
    void databaseDeferrableTriggerRejectsUnbalancedJournalEntry() {
        String operatingAccountId = findOperatingAccountId(issueToken("acme-gmbh", "clara@acme.de", Set.of("FINANCE_ADMIN")));
        UUID badEntryId = UUID.randomUUID();
        UUID badPostingId = UUID.randomUUID();

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update(
                """
                INSERT INTO journal_entries
                    (id, tenant_id, reference_type, reference_id, description, idempotency_key, currency, posted_by)
                VALUES (?, ?, 'MANUAL', 'bad-ref', 'Unbalanced test', ?, 'EUR', 'test')
                """,
                badEntryId,
                DemoDataSeeder.ACME_TENANT_ID,
                "bad-trigger-" + badEntryId
            );
            jdbcTemplate.update(
                """
                INSERT INTO ledger_postings
                    (id, tenant_id, journal_entry_id, account_id, direction, amount, balance_after)
                VALUES (?, ?, ?, ?, 'DEBIT', 100.0000, 100.0000)
                """,
                badPostingId,
                DemoDataSeeder.ACME_TENANT_ID,
                badEntryId,
                UUID.fromString(operatingAccountId)
            );
        })).hasMessageContaining("Double-entry violation");
    }
}
