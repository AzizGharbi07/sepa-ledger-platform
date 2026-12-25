package com.sepaledger.messaging;

import com.sepaledger.domain.OutboxEvent;
import com.sepaledger.repository.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Polls pending rows in {@code outbox_events} using {@code FOR UPDATE SKIP LOCKED}
 * and publishes them reliably to Kafka keyed by {@code tenantId:aggregateId}.
 */
@Component
@ConditionalOnProperty(name = "app.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayScheduler.class);

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final int batchSize;
    private final int maxRetries;
    private final Counter publishedCounter;
    private final Counter failedCounter;

    public OutboxRelayScheduler(
        OutboxEventRepository outboxEventRepository,
        KafkaTemplate<String, String> kafkaTemplate,
        MeterRegistry meterRegistry,
        @Value("${app.outbox.batch-size:50}") int batchSize,
        @Value("${app.outbox.max-retries:5}") int maxRetries
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.publishedCounter = Counter.builder("sepa.outbox.published")
            .description("Number of transactional outbox events published to Kafka")
            .register(meterRegistry);
        this.failedCounter = Counter.builder("sepa.outbox.failed")
            .description("Number of transactional outbox publish failures")
            .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:500}")
    @Transactional
    public int relayPendingBatch() {
        List<OutboxEvent> batch = outboxEventRepository.claimPendingBatch(batchSize);
        if (batch.isEmpty()) {
            return 0;
        }

        int published = 0;
        for (OutboxEvent event : batch) {
            String messageKey = event.getTenantId() + ":" + event.getAggregateId();
            try {
                kafkaTemplate.send(event.getTopic(), messageKey, event.getPayload()).get(5, TimeUnit.SECONDS);
                event.markPublished(Instant.now());
                outboxEventRepository.save(event);
                publishedCounter.increment();
                published++;
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                event.recordFailure(ex.getMessage(), maxRetries);
                outboxEventRepository.save(event);
                failedCounter.increment();
                log.warn("Failed to publish outbox event {} (attempt {}): {}",
                    event.getId(), event.getRetryCount(), ex.getMessage());
            }
        }
        return published;
    }
}
