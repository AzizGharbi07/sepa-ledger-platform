package com.sepaledger.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sepaledger.common.PiiMasker;
import com.sepaledger.domain.AuditLog;
import com.sepaledger.repository.AuditLogRepository;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotent Kafka consumer guaranteeing effectively-once audit log persistence and webhook fan-out
 * using the {@code processed_events(event_id, consumer_group)} deduplication table.
 */
@Component
public class AuditAndWebhookConsumer {

    private static final Logger log = LoggerFactory.getLogger(AuditAndWebhookConsumer.class);

    private final JdbcTemplate jdbcTemplate;
    private final AuditLogRepository auditLogRepository;
    private final WebhookDispatcherService webhookDispatcher;
    private final ObjectMapper objectMapper;
    private final String consumerGroup;

    public AuditAndWebhookConsumer(
        JdbcTemplate jdbcTemplate,
        AuditLogRepository auditLogRepository,
        WebhookDispatcherService webhookDispatcher,
        ObjectMapper objectMapper,
        @Value("${app.kafka.consumer-group:sepa-audit-webhook-consumer}") String consumerGroup
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditLogRepository = auditLogRepository;
        this.webhookDispatcher = webhookDispatcher;
        this.objectMapper = objectMapper;
        this.consumerGroup = consumerGroup;
    }

    @KafkaListener(
        topics = "${app.kafka.topics.transfers:sepa.transfers.events}",
        groupId = "${app.kafka.consumer-group:sepa-audit-webhook-consumer}"
    )
    @Transactional
    public void onTransferEvent(String payload) {
        JsonNode root;
        try {
            root = objectMapper.readTree(payload);
        } catch (Exception ex) {
            log.error("Discarding malformed Kafka event payload: {}", ex.getMessage());
            return;
        }

        UUID eventId = UUID.fromString(root.path("eventId").asText());
        UUID tenantId = UUID.fromString(root.path("tenantId").asText());
        String eventType = root.path("eventType").asText("UNKNOWN");
        String aggregateType = root.path("aggregateType").asText("TRANSFER");
        String aggregateId = root.path("aggregateId").asText("");
        JsonNode data = root.path("data");

        int inserted = jdbcTemplate.update(
            """
            INSERT INTO processed_events (event_id, consumer_group)
            VALUES (?, ?)
            ON CONFLICT (event_id, consumer_group) DO NOTHING
            """,
            eventId,
            consumerGroup
        );
        if (inserted == 0) {
            log.debug("Skipping duplicate Kafka event {} for consumer group {}", eventId, consumerGroup);
            return;
        }

        String actorId = data.path("actorId").asText("system");
        String summaryRaw = data.path("summary").asText(eventType)
            + " | amount=" + data.path("amount").asText("-")
            + " " + data.path("currency").asText("")
            + " | iban=" + data.path("beneficiaryIbanMasked").asText("-");
        String summaryMasked = PiiMasker.redactText(summaryRaw);
        if (summaryMasked.length() > 500) {
            summaryMasked = summaryMasked.substring(0, 500);
        }

        auditLogRepository.save(new AuditLog(
            UUID.randomUUID(),
            tenantId,
            eventId,
            eventType,
            actorId,
            aggregateType,
            aggregateId,
            summaryMasked,
            Instant.now()
        ));

        webhookDispatcher.dispatch(tenantId, eventId, eventType, payload);
    }
}
