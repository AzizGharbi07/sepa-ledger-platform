package com.sepaledger.api;

import com.sepaledger.common.DomainValidationException;
import com.sepaledger.common.PiiMasker;
import com.sepaledger.common.ResourceNotFoundException;
import com.sepaledger.domain.ApprovalDecision;
import com.sepaledger.domain.DecisionType;
import com.sepaledger.domain.TransferRequest;
import com.sepaledger.domain.TransferStatus;
import com.sepaledger.infra.redis.IdempotencyService;
import com.sepaledger.repository.ApprovalDecisionRepository;
import com.sepaledger.repository.TransferRequestRepository;
import com.sepaledger.security.TenantContext;
import com.sepaledger.service.TransferApprovalService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/transfers")
@Tag(name = "SEPA Transfers", description = "Idempotent transfer submission and four-eyes approval workflow")
public class TransferController {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    public static final String IDEMPOTENCY_REPLAYED_HEADER = "X-Idempotency-Replayed";

    private final TransferRequestRepository transferRepository;
    private final ApprovalDecisionRepository decisionRepository;
    private final TransferApprovalService approvalService;
    private final IdempotencyService idempotencyService;
    private final Counter createdCounter;
    private final Counter settledCounter;

    public TransferController(
        TransferRequestRepository transferRepository,
        ApprovalDecisionRepository decisionRepository,
        TransferApprovalService approvalService,
        IdempotencyService idempotencyService,
        MeterRegistry meterRegistry
    ) {
        this.transferRepository = transferRepository;
        this.decisionRepository = decisionRepository;
        this.approvalService = approvalService;
        this.idempotencyService = idempotencyService;
        this.createdCounter = Counter.builder("sepa.transfers.created")
            .description("Total SEPA transfer requests created")
            .register(meterRegistry);
        this.settledCounter = Counter.builder("sepa.transfers.settled")
            .description("Total SEPA transfer requests settled into double-entry ledger")
            .register(meterRegistry);
    }

    public record CreateTransferRequest(
        @NotNull(message = "sourceAccountId is required") UUID sourceAccountId,
        @NotBlank(message = "beneficiaryName is required") @Size(max = 140) String beneficiaryName,
        @NotBlank(message = "beneficiaryIban is required") @Size(max = 42) String beneficiaryIban,
        @NotNull(message = "amount is required") @DecimalMin(value = "0.01", message = "amount must be >= 0.01") BigDecimal amount,
        @Size(max = 3) String currency,
        @Size(max = 140) String remittanceInfo
    ) {
    }

    public record ApprovalActionRequest(@Size(max = 255) String comment) {
    }

    public record DecisionView(
        UUID id,
        String actorId,
        String actorRole,
        DecisionType decision,
        String comment,
        Instant decidedAt
    ) {
        static DecisionView from(ApprovalDecision decision) {
            return new DecisionView(
                decision.getId(),
                decision.getActorId(),
                decision.getActorRole(),
                decision.getDecision(),
                decision.getComment(),
                decision.getDecidedAt()
            );
        }
    }

    public record TransferResponse(
        UUID id,
        UUID sourceAccountId,
        String beneficiaryName,
        String beneficiaryIbanMasked,
        BigDecimal amount,
        String currency,
        String remittanceInfo,
        TransferStatus status,
        short requiredApprovals,
        short approvalsReceived,
        String idempotencyKey,
        String requestedBy,
        String managerApprovedBy,
        Instant managerApprovedAt,
        String financeApprovedBy,
        Instant financeApprovedAt,
        String rejectedBy,
        String rejectionReason,
        Instant settledAt,
        UUID journalEntryId,
        Long version,
        Instant createdAt,
        List<DecisionView> decisions
    ) {
        static TransferResponse from(TransferRequest t, List<ApprovalDecision> decisions) {
            return new TransferResponse(
                t.getId(),
                t.getSourceAccountId(),
                t.getBeneficiaryName(),
                PiiMasker.maskIban(t.getBeneficiaryIban()),
                t.getAmount(),
                t.getCurrency(),
                t.getRemittanceInfo(),
                t.getStatus(),
                t.getRequiredApprovals(),
                t.getApprovalsReceived(),
                t.getIdempotencyKey(),
                t.getRequestedBy(),
                t.getManagerApprovedBy(),
                t.getManagerApprovedAt(),
                t.getFinanceApprovedBy(),
                t.getFinanceApprovedAt(),
                t.getRejectedBy(),
                t.getRejectionReason(),
                t.getSettledAt(),
                t.getJournalEntryId(),
                t.getVersion(),
                t.getCreatedAt(),
                decisions.stream().map(DecisionView::from).toList()
            );
        }
    }

    @GetMapping
    @Operation(summary = "List SEPA transfer requests for the authenticated tenant")
    public List<TransferResponse> listTransfers(@RequestParam(required = false) TransferStatus status) {
        var principal = TenantContext.current();
        List<TransferRequest> items = status == null
            ? transferRepository.findAllByTenantIdOrderByCreatedAtDesc(principal.tenantId())
            : transferRepository.findAllByTenantIdAndStatusOrderByCreatedAtDesc(principal.tenantId(), status);
        return items.stream()
            .map(t -> TransferResponse.from(t, decisionRepository.findAllByTransferRequestIdOrderByDecidedAtAsc(t.getId())))
            .toList();
    }

    @GetMapping("/{transferId}")
    @Operation(summary = "Fetch a single SEPA transfer request strictly scoped to the authenticated tenant")
    public TransferResponse getTransfer(@PathVariable UUID transferId) {
        var principal = TenantContext.current();
        TransferRequest transfer = transferRepository.findByIdAndTenantId(transferId, principal.tenantId())
            .orElseThrow(() -> new ResourceNotFoundException("TRANSFER_NOT_FOUND", "Transfer not found"));
        return TransferResponse.from(
            transfer,
            decisionRepository.findAllByTransferRequestIdOrderByDecidedAtAsc(transfer.getId())
        );
    }

    @PostMapping
    @Operation(summary = "Create an idempotent SEPA transfer request (requires Idempotency-Key header)")
    public ResponseEntity<TransferResponse> createTransfer(
        @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
        @Valid @RequestBody CreateTransferRequest request
    ) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128) {
            throw new DomainValidationException(
                "MISSING_IDEMPOTENCY_KEY",
                "Idempotency-Key header is required (1-128 characters)"
            );
        }
        var principal = TenantContext.current();
        String trimmedKey = idempotencyKey.trim();

        var result = idempotencyService.execute(
            principal.tenantId(),
            trimmedKey,
            request,
            TransferResponse.class,
            HttpStatus.CREATED.value(),
            () -> {
                TransferRequest created = approvalService.initiateTransfer(
                    principal.tenantId(),
                    principal.userId(),
                    trimmedKey,
                    new TransferApprovalService.InitiateTransferCommand(
                        request.sourceAccountId(),
                        request.beneficiaryName(),
                        request.beneficiaryIban(),
                        request.amount(),
                        request.currency(),
                        request.remittanceInfo()
                    )
                );
                createdCounter.increment();
                return TransferResponse.from(created, List.of());
            }
        );

        return ResponseEntity.status(result.status())
            .header(IDEMPOTENCY_REPLAYED_HEADER, String.valueOf(result.replayed()))
            .body(result.body());
    }

    @PostMapping("/{transferId}/approve")
    @PreAuthorize("hasAnyRole('MANAGER','FINANCE_ADMIN')")
    @Operation(summary = "Approve a SEPA transfer (enforces Vier-Augen-Prinzip and dual-approval tiers)")
    public TransferResponse approve(
        @PathVariable UUID transferId,
        @Valid @RequestBody(required = false) ApprovalActionRequest request
    ) {
        var principal = TenantContext.current();
        String comment = request == null ? null : request.comment();
        TransferRequest updated = approvalService.approveTransfer(
            principal.tenantId(),
            transferId,
            principal.userId(),
            principal.roles(),
            comment
        );
        if (updated.getStatus() == TransferStatus.SETTLED) {
            settledCounter.increment();
        }
        return TransferResponse.from(
            updated,
            decisionRepository.findAllByTransferRequestIdOrderByDecidedAtAsc(updated.getId())
        );
    }

    @PostMapping("/{transferId}/reject")
    @PreAuthorize("hasAnyRole('MANAGER','FINANCE_ADMIN')")
    @Operation(summary = "Reject a pending SEPA transfer")
    public TransferResponse reject(
        @PathVariable UUID transferId,
        @Valid @RequestBody(required = false) ApprovalActionRequest request
    ) {
        var principal = TenantContext.current();
        String reason = request == null ? null : request.comment();
        TransferRequest updated = approvalService.rejectTransfer(
            principal.tenantId(),
            transferId,
            principal.userId(),
            principal.roles(),
            reason
        );
        return TransferResponse.from(
            updated,
            decisionRepository.findAllByTransferRequestIdOrderByDecidedAtAsc(updated.getId())
        );
    }

    @PostMapping("/{transferId}/cancel")
    @Operation(summary = "Cancel a pending transfer (initiator or FINANCE_ADMIN only)")
    public TransferResponse cancel(@PathVariable UUID transferId) {
        var principal = TenantContext.current();
        TransferRequest updated = approvalService.cancelTransfer(
            principal.tenantId(),
            transferId,
            principal.userId(),
            principal.roles()
        );
        return TransferResponse.from(
            updated,
            decisionRepository.findAllByTransferRequestIdOrderByDecidedAtAsc(updated.getId())
        );
    }
}
