package com.sepaledger.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sepaledger.domain.OutboxEvent;
import com.sepaledger.repository.OutboxEventRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes domain events into outbox_events inside the caller's active database transaction.
 */
@Component
public class OutboxEventWriter {

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    public OutboxEventWriter(OutboxEventRepository outboxEventRepository, ObjectMapper objectMapper) {
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent enqueue(
        UUID tenantId,
        String aggregateType,
        UUID aggregateId,
        String eventType,
        String topic,
        Map<String, Object> data
    ) {
        UUID eventId = UUID.randomUUID();
        Instant now = Instant.now();

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId.toString());
        envelope.put("tenantId", tenantId.toString());
        envelope.put("aggregateType", aggregateType);
        envelope.put("aggregateId", aggregateId.toString());
        envelope.put("eventType", eventType);
        envelope.put("occurredAt", now.toString());
        envelope.put("data", data);

        String payload = serialize(envelope);
        OutboxEvent event = new OutboxEvent(
            eventId,
            tenantId,
            aggregateType,
            aggregateId,
            eventType,
            topic,
            payload,
            now
        );
        return outboxEventRepository.save(event);
    }

    private String serialize(Map<String, Object> envelope) {
        try {
            return objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox event payload", ex);
        }
    }
}
