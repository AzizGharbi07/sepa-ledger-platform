package com.sepaledger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tenants")
public class Tenant {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true, length = 64)
    private String slug;

    @Column(nullable = false, length = 160)
    private String name;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "default_currency", nullable = false, length = 3, columnDefinition = "CHAR(3)")
    private String defaultCurrency;

    @Column(name = "dual_approval_threshold", nullable = false, precision = 19, scale = 4)
    private BigDecimal dualApprovalThreshold;

    @Column(name = "daily_transfer_limit", nullable = false, precision = 19, scale = 4)
    private BigDecimal dailyTransferLimit;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Tenant() {
    }

    public Tenant(
        UUID id,
        String slug,
        String name,
        String defaultCurrency,
        BigDecimal dualApprovalThreshold,
        BigDecimal dailyTransferLimit,
        boolean active,
        Instant createdAt
    ) {
        this.id = id;
        this.slug = slug;
        this.name = name;
        this.defaultCurrency = defaultCurrency;
        this.dualApprovalThreshold = dualApprovalThreshold;
        this.dailyTransferLimit = dailyTransferLimit;
        this.active = active;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getSlug() {
        return slug;
    }

    public String getName() {
        return name;
    }

    public String getDefaultCurrency() {
        return defaultCurrency;
    }

    public BigDecimal getDualApprovalThreshold() {
        return dualApprovalThreshold;
    }

    public BigDecimal getDailyTransferLimit() {
        return dailyTransferLimit;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
