package com.sepaledger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "webhook_deliveries")
public class WebhookDelivery {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "endpoint_id", nullable = false)
    private UUID endpointId;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(nullable = false, length = 128)
    private String signature;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private WebhookDeliveryStatus status;

    @Column(name = "error_message", length = 512)
    private String errorMessage;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "delivered_at", nullable = false)
    private Instant deliveredAt;

    protected WebhookDelivery() {
    }

    public WebhookDelivery(
        UUID id,
        UUID tenantId,
        UUID endpointId,
        UUID eventId,
        String eventType,
        String signature,
        Integer httpStatus,
        WebhookDeliveryStatus status,
        String errorMessage,
        int attemptCount,
        Instant deliveredAt
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.endpointId = endpointId;
        this.eventId = eventId;
        this.eventType = eventType;
        this.signature = signature;
        this.httpStatus = httpStatus;
        this.status = status;
        this.errorMessage = errorMessage;
        this.attemptCount = attemptCount;
        this.deliveredAt = deliveredAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getEndpointId() {
        return endpointId;
    }

    public UUID getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getSignature() {
        return signature;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public WebhookDeliveryStatus getStatus() {
        return status;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public Instant getDeliveredAt() {
        return deliveredAt;
    }
}
