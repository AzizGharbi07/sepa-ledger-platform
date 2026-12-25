package com.sepaledger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "journal_entries")
public class JournalEntry {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "reference_type", nullable = false, length = 40)
    private String referenceType;

    @Column(name = "reference_id", nullable = false, length = 100)
    private String referenceId;

    @Column(nullable = false, length = 255)
    private String description;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3, columnDefinition = "CHAR(3)")
    private String currency;

    @Column(name = "posted_by", nullable = false, length = 128)
    private String postedBy;

    @Column(name = "posted_at", nullable = false)
    private Instant postedAt;

    protected JournalEntry() {
    }

    public JournalEntry(
        UUID id,
        UUID tenantId,
        String referenceType,
        String referenceId,
        String description,
        String idempotencyKey,
        String currency,
        String postedBy,
        Instant postedAt
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.referenceType = referenceType;
        this.referenceId = referenceId;
        this.description = description;
        this.idempotencyKey = idempotencyKey;
        this.currency = currency;
        this.postedBy = postedBy;
        this.postedAt = postedAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public String getReferenceType() {
        return referenceType;
    }

    public String getReferenceId() {
        return referenceId;
    }

    public String getDescription() {
        return description;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getCurrency() {
        return currency;
    }

    public String getPostedBy() {
        return postedBy;
    }

    public Instant getPostedAt() {
        return postedAt;
    }
}
