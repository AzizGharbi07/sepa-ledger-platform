package com.sepaledger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "transfer_requests")
public class TransferRequest {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "source_account_id", nullable = false)
    private UUID sourceAccountId;

    @Column(name = "beneficiary_name", nullable = false, length = 140)
    private String beneficiaryName;

    @Column(name = "beneficiary_iban", nullable = false, length = 34)
    private String beneficiaryIban;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3, columnDefinition = "CHAR(3)")
    private String currency;

    @Column(name = "remittance_info", length = 140)
    private String remittanceInfo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private TransferStatus status;

    @Column(name = "required_approvals", nullable = false)
    private short requiredApprovals;

    @Column(name = "approvals_received", nullable = false)
    private short approvalsReceived;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "requested_by", nullable = false, length = 128)
    private String requestedBy;

    @Column(name = "manager_approved_by", length = 128)
    private String managerApprovedBy;

    @Column(name = "manager_approved_at")
    private Instant managerApprovedAt;

    @Column(name = "finance_approved_by", length = 128)
    private String financeApprovedBy;

    @Column(name = "finance_approved_at")
    private Instant financeApprovedAt;

    @Column(name = "rejected_by", length = 128)
    private String rejectedBy;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    @Column(name = "rejection_reason", length = 255)
    private String rejectionReason;

    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "journal_entry_id")
    private UUID journalEntryId;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected TransferRequest() {
    }

    public TransferRequest(
        UUID id,
        UUID tenantId,
        UUID sourceAccountId,
        String beneficiaryName,
        String beneficiaryIban,
        BigDecimal amount,
        String currency,
        String remittanceInfo,
        short requiredApprovals,
        String idempotencyKey,
        String requestedBy,
        Instant createdAt
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.sourceAccountId = sourceAccountId;
        this.beneficiaryName = beneficiaryName;
        this.beneficiaryIban = beneficiaryIban;
        this.amount = amount;
        this.currency = currency;
        this.remittanceInfo = remittanceInfo;
        this.status = TransferStatus.PENDING_APPROVAL;
        this.requiredApprovals = requiredApprovals;
        this.approvalsReceived = 0;
        this.idempotencyKey = idempotencyKey;
        this.requestedBy = requestedBy;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getSourceAccountId() {
        return sourceAccountId;
    }

    public String getBeneficiaryName() {
        return beneficiaryName;
    }

    public String getBeneficiaryIban() {
        return beneficiaryIban;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public String getRemittanceInfo() {
        return remittanceInfo;
    }

    public TransferStatus getStatus() {
        return status;
    }

    public short getRequiredApprovals() {
        return requiredApprovals;
    }

    public short getApprovalsReceived() {
        return approvalsReceived;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestedBy() {
        return requestedBy;
    }

    public String getManagerApprovedBy() {
        return managerApprovedBy;
    }

    public Instant getManagerApprovedAt() {
        return managerApprovedAt;
    }

    public String getFinanceApprovedBy() {
        return financeApprovedBy;
    }

    public Instant getFinanceApprovedAt() {
        return financeApprovedAt;
    }

    public String getRejectedBy() {
        return rejectedBy;
    }

    public Instant getRejectedAt() {
        return rejectedAt;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public Instant getSettledAt() {
        return settledAt;
    }

    public UUID getJournalEntryId() {
        return journalEntryId;
    }

    public Long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void recordManagerApproval(String actorId, Instant timestamp) {
        this.managerApprovedBy = actorId;
        this.managerApprovedAt = timestamp;
        this.approvalsReceived = (short) (this.approvalsReceived + 1);
        this.status = TransferStatus.MANAGER_APPROVED;
        this.updatedAt = timestamp;
    }

    public void settle(String actorId, boolean asFinanceAdmin, UUID journalEntryId, Instant timestamp) {
        if (asFinanceAdmin) {
            this.financeApprovedBy = actorId;
            this.financeApprovedAt = timestamp;
        } else {
            this.managerApprovedBy = actorId;
            this.managerApprovedAt = timestamp;
        }
        this.approvalsReceived = (short) (this.approvalsReceived + 1);
        this.status = TransferStatus.SETTLED;
        this.journalEntryId = journalEntryId;
        this.settledAt = timestamp;
        this.updatedAt = timestamp;
    }

    public void reject(String actorId, String reason, Instant timestamp) {
        this.rejectedBy = actorId;
        this.rejectedAt = timestamp;
        this.rejectionReason = reason;
        this.status = TransferStatus.REJECTED;
        this.updatedAt = timestamp;
    }

    public void cancel(Instant timestamp) {
        this.status = TransferStatus.CANCELLED;
        this.updatedAt = timestamp;
    }
}
