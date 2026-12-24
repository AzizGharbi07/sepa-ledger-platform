package com.sepaledger.service;

import com.sepaledger.common.ConflictException;
import com.sepaledger.common.DomainValidationException;
import com.sepaledger.common.IbanValidator;
import com.sepaledger.common.InsufficientFundsException;
import com.sepaledger.common.PiiMasker;
import com.sepaledger.common.ResourceNotFoundException;
import com.sepaledger.domain.Account;
import com.sepaledger.domain.AccountType;
import com.sepaledger.domain.ApprovalDecision;
import com.sepaledger.domain.DecisionType;
import com.sepaledger.domain.PostingDirection;
import com.sepaledger.domain.Tenant;
import com.sepaledger.domain.TransferRequest;
import com.sepaledger.domain.TransferStatus;
import com.sepaledger.repository.AccountRepository;
import com.sepaledger.repository.ApprovalDecisionRepository;
import com.sepaledger.repository.TenantRepository;
import com.sepaledger.repository.TransferRequestRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implements SEPA transfer creation, daily limits, four-eyes (Vier-Augen-Prinzip) approvals,
 * atomic double-entry settlement, and transactional outbox event emission.
 */
@Service
public class TransferApprovalService {

    public static final String ROLE_EMPLOYEE = "EMPLOYEE";
    public static final String ROLE_MANAGER = "MANAGER";
    public static final String ROLE_FINANCE_ADMIN = "FINANCE_ADMIN";

    private static final Set<TransferStatus> ACTIVE_DAILY_STATUSES = EnumSet.of(
        TransferStatus.PENDING_APPROVAL,
        TransferStatus.MANAGER_APPROVED,
        TransferStatus.SETTLED
    );

    private final TenantRepository tenantRepository;
    private final AccountRepository accountRepository;
    private final TransferRequestRepository transferRepository;
    private final ApprovalDecisionRepository decisionRepository;
    private final DoubleEntryLedgerService ledgerService;
    private final OutboxEventWriter outboxWriter;
    private final String transfersTopic;
    private final String ledgerTopic;

    public TransferApprovalService(
        TenantRepository tenantRepository,
        AccountRepository accountRepository,
        TransferRequestRepository transferRepository,
        ApprovalDecisionRepository decisionRepository,
        DoubleEntryLedgerService ledgerService,
        OutboxEventWriter outboxWriter,
        @Value("${app.kafka.topics.transfers:sepa.transfers.events}") String transfersTopic,
        @Value("${app.kafka.topics.ledger:sepa.ledger.events}") String ledgerTopic
    ) {
        this.tenantRepository = tenantRepository;
        this.accountRepository = accountRepository;
        this.transferRepository = transferRepository;
        this.decisionRepository = decisionRepository;
        this.ledgerService = ledgerService;
        this.outboxWriter = outboxWriter;
        this.transfersTopic = transfersTopic;
        this.ledgerTopic = ledgerTopic;
    }

    public record InitiateTransferCommand(
        UUID sourceAccountId,
        String beneficiaryName,
        String beneficiaryIban,
        BigDecimal amount,
        String currency,
        String remittanceInfo
    ) {
    }

    @Transactional
    public TransferRequest initiateTransfer(
        UUID tenantId,
        String actorId,
        String idempotencyKey,
        InitiateTransferCommand cmd
    ) {
        var existing = transferRepository.findByTenantIdAndIdempotencyKey(tenantId, idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }

        Tenant tenant = requireTenant(tenantId);
        BigDecimal normalizedAmount = validateSepaAmount(cmd.amount());
        String normalizedIban = IbanValidator.validateAndNormalize(cmd.beneficiaryIban());
        String currency = (cmd.currency() == null || cmd.currency().isBlank()) ? tenant.getDefaultCurrency() : cmd.currency();

        if (!tenant.getDefaultCurrency().equals(currency)) {
            throw new DomainValidationException(
                "UNSUPPORTED_CURRENCY",
                "SEPA transfers must use tenant currency " + tenant.getDefaultCurrency()
            );
        }

        Account sourceAccount = accountRepository.findByIdAndTenantId(cmd.sourceAccountId(), tenantId)
            .orElseThrow(() -> new ResourceNotFoundException("ACCOUNT_NOT_FOUND", "Source account not found"));

        if (sourceAccount.getType() != AccountType.OPERATING) {
            throw new DomainValidationException(
                "INVALID_SOURCE_ACCOUNT",
                "SEPA transfers can only be initiated from an OPERATING account"
            );
        }
        if (sourceAccount.getBalance().compareTo(normalizedAmount) < 0) {
            throw new InsufficientFundsException("Insufficient available balance for requested SEPA transfer");
        }

        Instant startOfDay = LocalDate.now(ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC);
        BigDecimal dailyUsed = transferRepository.sumAmountSince(tenantId, ACTIVE_DAILY_STATUSES, startOfDay);
        if (dailyUsed.add(normalizedAmount).compareTo(tenant.getDailyTransferLimit()) > 0) {
            throw new ConflictException(
                "DAILY_LIMIT_EXCEEDED",
                "Transfer exceeds tenant daily limit of " + tenant.getDailyTransferLimit() + " " + currency
            );
        }

        short requiredApprovals = normalizedAmount.compareTo(tenant.getDualApprovalThreshold()) > 0 ? (short) 2 : (short) 1;
        Instant now = Instant.now();

        TransferRequest transfer = new TransferRequest(
            UUID.randomUUID(),
            tenantId,
            sourceAccount.getId(),
            cmd.beneficiaryName().trim(),
            normalizedIban,
            normalizedAmount,
            currency,
            cmd.remittanceInfo() == null ? null : cmd.remittanceInfo().trim(),
            requiredApprovals,
            idempotencyKey,
            actorId,
            now
        );
        transferRepository.save(transfer);

        outboxWriter.enqueue(
            tenantId,
            "TRANSFER",
            transfer.getId(),
            "TransferCreated",
            transfersTopic,
            transferPayload(transfer, actorId, "Created SEPA transfer")
        );

        return transfer;
    }

    @Transactional
    public TransferRequest approveTransfer(
        UUID tenantId,
        UUID transferId,
        String actorId,
        Set<String> roles,
        String comment
    ) {
        TransferRequest transfer = requireTransfer(tenantId, transferId);
        if (transfer.getStatus() == TransferStatus.SETTLED
            || transfer.getStatus() == TransferStatus.REJECTED
            || transfer.getStatus() == TransferStatus.CANCELLED) {
            throw new ConflictException(
                "INVALID_TRANSFER_STATE",
                "Transfer cannot be approved in status " + transfer.getStatus()
            );
        }

        boolean isManager = roles.contains(ROLE_MANAGER);
        boolean isFinanceAdmin = roles.contains(ROLE_FINANCE_ADMIN);
        if (!isManager && !isFinanceAdmin) {
            throw new AccessDeniedException("Only MANAGER or FINANCE_ADMIN can approve transfers");
        }

        // Vier-Augen-Prinzip: initiator can never approve their own transfer.
        if (actorId.equals(transfer.getRequestedBy())) {
            throw new ConflictException(
                "FOUR_EYES_VIOLATION",
                "Initiator cannot approve their own SEPA transfer (Vier-Augen-Prinzip)"
            );
        }

        Instant now = Instant.now();
        if (transfer.getRequiredApprovals() == 1) {
            String actorRole = isFinanceAdmin ? ROLE_FINANCE_ADMIN : ROLE_MANAGER;
            return settleTransfer(transfer, actorId, actorRole, isFinanceAdmin, comment, now);
        }

        // Dual-approval tier: step 1 requires MANAGER, step 2 requires distinct FINANCE_ADMIN.
        if (transfer.getStatus() == TransferStatus.PENDING_APPROVAL) {
            if (!isManager) {
                throw new AccessDeniedException("Dual-approval step 1 requires MANAGER role");
            }
            transfer.recordManagerApproval(actorId, now);
            transferRepository.save(transfer);
            decisionRepository.save(new ApprovalDecision(
                UUID.randomUUID(), tenantId, transfer.getId(), actorId, ROLE_MANAGER, DecisionType.APPROVE, comment, now
            ));
            outboxWriter.enqueue(
                tenantId,
                "TRANSFER",
                transfer.getId(),
                "TransferManagerApproved",
                transfersTopic,
                transferPayload(transfer, actorId, "Manager approval recorded")
            );
            return transfer;
        }

        // Status is MANAGER_APPROVED -> requires distinct FINANCE_ADMIN
        if (!isFinanceAdmin) {
            throw new AccessDeniedException("Dual-approval step 2 requires FINANCE_ADMIN role");
        }
        if (actorId.equals(transfer.getManagerApprovedBy())) {
            throw new ConflictException(
                "FOUR_EYES_VIOLATION",
                "Finance Admin approval must be performed by a different person than the Manager approver"
            );
        }
        return settleTransfer(transfer, actorId, ROLE_FINANCE_ADMIN, true, comment, now);
    }

    @Transactional
    public TransferRequest rejectTransfer(
        UUID tenantId,
        UUID transferId,
        String actorId,
        Set<String> roles,
        String reason
    ) {
        if (!roles.contains(ROLE_MANAGER) && !roles.contains(ROLE_FINANCE_ADMIN)) {
            throw new AccessDeniedException("Only MANAGER or FINANCE_ADMIN can reject transfers");
        }
        TransferRequest transfer = requireTransfer(tenantId, transferId);
        if (transfer.getStatus() != TransferStatus.PENDING_APPROVAL
            && transfer.getStatus() != TransferStatus.MANAGER_APPROVED) {
            throw new ConflictException(
                "INVALID_TRANSFER_STATE",
                "Transfer cannot be rejected in status " + transfer.getStatus()
            );
        }

        Instant now = Instant.now();
        String effectiveReason = (reason == null || reason.isBlank()) ? "Rejected by approver" : reason.trim();
        transfer.reject(actorId, effectiveReason, now);
        transferRepository.save(transfer);

        String role = roles.contains(ROLE_FINANCE_ADMIN) ? ROLE_FINANCE_ADMIN : ROLE_MANAGER;
        decisionRepository.save(new ApprovalDecision(
            UUID.randomUUID(), tenantId, transfer.getId(), actorId, role, DecisionType.REJECT, effectiveReason, now
        ));
        outboxWriter.enqueue(
            tenantId,
            "TRANSFER",
            transfer.getId(),
            "TransferRejected",
            transfersTopic,
            transferPayload(transfer, actorId, "Transfer rejected: " + effectiveReason)
        );
        return transfer;
    }

    @Transactional
    public TransferRequest cancelTransfer(UUID tenantId, UUID transferId, String actorId, Set<String> roles) {
        TransferRequest transfer = requireTransfer(tenantId, transferId);
        boolean isOwner = actorId.equals(transfer.getRequestedBy());
        if (!isOwner && !roles.contains(ROLE_FINANCE_ADMIN)) {
            throw new AccessDeniedException("Only the transfer initiator or FINANCE_ADMIN can cancel");
        }
        if (transfer.getStatus() != TransferStatus.PENDING_APPROVAL) {
            throw new ConflictException(
                "INVALID_TRANSFER_STATE",
                "Only PENDING_APPROVAL transfers can be cancelled"
            );
        }
        Instant now = Instant.now();
        transfer.cancel(now);
        transferRepository.save(transfer);

        String role = roles.contains(ROLE_FINANCE_ADMIN) ? ROLE_FINANCE_ADMIN : ROLE_EMPLOYEE;
        decisionRepository.save(new ApprovalDecision(
            UUID.randomUUID(), tenantId, transfer.getId(), actorId, role, DecisionType.CANCEL, "Cancelled by user", now
        ));
        outboxWriter.enqueue(
            tenantId,
            "TRANSFER",
            transfer.getId(),
            "TransferCancelled",
            transfersTopic,
            transferPayload(transfer, actorId, "Transfer cancelled")
        );
        return transfer;
    }

    private TransferRequest settleTransfer(
        TransferRequest transfer,
        String actorId,
        String actorRole,
        boolean asFinanceAdmin,
        String comment,
        Instant now
    ) {
        Account clearingAccount = accountRepository
            .findByTenantIdAndType(transfer.getTenantId(), AccountType.SETTLEMENT_CLEARING)
            .orElseThrow(() -> new ResourceNotFoundException(
                "CLEARING_ACCOUNT_NOT_FOUND",
                "Tenant has no configured SETTLEMENT_CLEARING account"
            ));

        var journalResult = ledgerService.postJournalEntry(
            transfer.getTenantId(),
            "SEPA_TRANSFER",
            transfer.getId().toString(),
            "SEPA settlement to " + PiiMasker.maskIban(transfer.getBeneficiaryIban()),
            "settle-" + transfer.getId(),
            transfer.getCurrency(),
            actorId,
            List.of(
                new DoubleEntryLedgerService.PostingLeg(
                    clearingAccount.getId(),
                    PostingDirection.DEBIT,
                    transfer.getAmount()
                ),
                new DoubleEntryLedgerService.PostingLeg(
                    transfer.getSourceAccountId(),
                    PostingDirection.CREDIT,
                    transfer.getAmount()
                )
            )
        );

        transfer.settle(actorId, asFinanceAdmin, journalResult.entry().getId(), now);
        transferRepository.save(transfer);

        decisionRepository.save(new ApprovalDecision(
            UUID.randomUUID(),
            transfer.getTenantId(),
            transfer.getId(),
            actorId,
            actorRole,
            DecisionType.APPROVE,
            comment,
            now
        ));

        outboxWriter.enqueue(
            transfer.getTenantId(),
            "TRANSFER",
            transfer.getId(),
            "TransferSettled",
            transfersTopic,
            transferPayload(transfer, actorId, "Transfer settled via journal " + journalResult.entry().getId())
        );

        Map<String, Object> ledgerData = new LinkedHashMap<>();
        ledgerData.put("journalEntryId", journalResult.entry().getId().toString());
        ledgerData.put("transferId", transfer.getId().toString());
        ledgerData.put("amount", transfer.getAmount().toPlainString());
        ledgerData.put("currency", transfer.getCurrency());
        ledgerData.put("actorId", actorId);
        outboxWriter.enqueue(
            transfer.getTenantId(),
            "LEDGER",
            journalResult.entry().getId(),
            "LedgerEntryPosted",
            ledgerTopic,
            ledgerData
        );

        return transfer;
    }

    private Tenant requireTenant(UUID tenantId) {
        return tenantRepository.findById(tenantId)
            .orElseThrow(() -> new ResourceNotFoundException("TENANT_NOT_FOUND", "Tenant not found: " + tenantId));
    }

    private TransferRequest requireTransfer(UUID tenantId, UUID transferId) {
        return transferRepository.findByIdAndTenantId(transferId, tenantId)
            .orElseThrow(() -> new ResourceNotFoundException("TRANSFER_NOT_FOUND", "Transfer not found: " + transferId));
    }

    private BigDecimal validateSepaAmount(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new DomainValidationException("INVALID_AMOUNT", "Transfer amount must be strictly positive");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            throw new DomainValidationException("INVALID_PRECISION", "SEPA EUR amounts support at most 2 decimal places");
        }
        return amount.setScale(DoubleEntryLedgerService.MONEY_SCALE, RoundingMode.UNNECESSARY);
    }

    private Map<String, Object> transferPayload(TransferRequest transfer, String actorId, String summary) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("transferId", transfer.getId().toString());
        data.put("status", transfer.getStatus().name());
        data.put("amount", transfer.getAmount().toPlainString());
        data.put("currency", transfer.getCurrency());
        data.put("beneficiaryName", transfer.getBeneficiaryName());
        data.put("beneficiaryIbanMasked", PiiMasker.maskIban(transfer.getBeneficiaryIban()));
        data.put("requiredApprovals", transfer.getRequiredApprovals());
        data.put("approvalsReceived", transfer.getApprovalsReceived());
        data.put("actorId", actorId);
        data.put("summary", summary);
        if (transfer.getJournalEntryId() != null) {
            data.put("journalEntryId", transfer.getJournalEntryId().toString());
        }
        return data;
    }
}
