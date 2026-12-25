package com.sepaledger.api;

import com.sepaledger.domain.AuditLog;
import com.sepaledger.domain.OutboxEvent;
import com.sepaledger.domain.OutboxStatus;
import com.sepaledger.repository.AuditLogRepository;
import com.sepaledger.repository.OutboxEventRepository;
import com.sepaledger.security.TenantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Audit & Outbox", description = "Kafka-consumed PII-masked audit logs and transactional outbox stats")
public class AuditController {

    private final AuditLogRepository auditLogRepository;
    private final OutboxEventRepository outboxEventRepository;

    public AuditController(AuditLogRepository auditLogRepository, OutboxEventRepository outboxEventRepository) {
        this.auditLogRepository = auditLogRepository;
        this.outboxEventRepository = outboxEventRepository;
    }

    public record AuditLogView(
        UUID id,
        UUID eventId,
        String eventType,
        String actorId,
        String resourceType,
        String resourceId,
        String summaryMasked,
        Instant createdAt
    ) {
        static AuditLogView from(AuditLog log) {
            return new AuditLogView(
                log.getId(),
                log.getEventId(),
                log.getEventType(),
                log.getActorId(),
                log.getResourceType(),
                log.getResourceId(),
                log.getSummaryMasked(),
                log.getCreatedAt()
            );
        }
    }

    public record OutboxEventView(
        UUID id,
        String eventType,
        String topic,
        OutboxStatus status,
        int retryCount,
        Instant createdAt,
        Instant publishedAt
    ) {
        static OutboxEventView from(OutboxEvent e) {
            return new OutboxEventView(
                e.getId(),
                e.getEventType(),
                e.getTopic(),
                e.getStatus(),
                e.getRetryCount(),
                e.getCreatedAt(),
                e.getPublishedAt()
            );
        }
    }

    public record OutboxStatsResponse(
        long pending,
        long published,
        long failed,
        List<OutboxEventView> recentEvents
    ) {
    }

    @GetMapping("/audit-logs")
    @Operation(summary = "List recent PII-masked audit log entries consumed from Kafka")
    public List<AuditLogView> listAuditLogs() {
        var principal = TenantContext.current();
        return auditLogRepository.findTop100ByTenantIdOrderByCreatedAtDesc(principal.tenantId()).stream()
            .map(AuditLogView::from)
            .toList();
    }

    @GetMapping("/outbox/stats")
    @Operation(summary = "Return transactional outbox publish metrics and recent events")
    public OutboxStatsResponse outboxStats() {
        var principal = TenantContext.current();
        UUID tenantId = principal.tenantId();
        return new OutboxStatsResponse(
            outboxEventRepository.countByTenantIdAndStatus(tenantId, OutboxStatus.PENDING),
            outboxEventRepository.countByTenantIdAndStatus(tenantId, OutboxStatus.PUBLISHED),
            outboxEventRepository.countByTenantIdAndStatus(tenantId, OutboxStatus.FAILED),
            outboxEventRepository.findTop50ByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(OutboxEventView::from)
                .toList()
        );
    }
}
