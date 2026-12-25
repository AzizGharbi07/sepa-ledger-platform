package com.sepaledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.sepaledger.common.ConflictException;
import com.sepaledger.domain.Account;
import com.sepaledger.domain.AccountType;
import com.sepaledger.domain.ApprovalDecision;
import com.sepaledger.domain.JournalEntry;
import com.sepaledger.domain.Tenant;
import com.sepaledger.domain.TransferRequest;
import com.sepaledger.domain.TransferStatus;
import com.sepaledger.repository.AccountRepository;
import com.sepaledger.repository.ApprovalDecisionRepository;
import com.sepaledger.repository.TenantRepository;
import com.sepaledger.repository.TransferRequestRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

@ExtendWith(MockitoExtension.class)
class TransferApprovalServiceTest {

    @Mock
    private TenantRepository tenantRepository;
    @Mock
    private AccountRepository accountRepository;
    @Mock
    private TransferRequestRepository transferRepository;
    @Mock
    private ApprovalDecisionRepository decisionRepository;
    @Mock
    private DoubleEntryLedgerService ledgerService;
    @Mock
    private OutboxEventWriter outboxWriter;

    private TransferApprovalService service;
    private UUID tenantId;
    private Tenant tenant;
    private Account operating;
    private Account clearing;

    @BeforeEach
    void setUp() {
        service = new TransferApprovalService(
            tenantRepository,
            accountRepository,
            transferRepository,
            decisionRepository,
            ledgerService,
            outboxWriter,
            "sepa.transfers.events",
            "sepa.ledger.events"
        );
        tenantId = UUID.randomUUID();
        tenant = new Tenant(
            tenantId,
            "acme-gmbh",
            "Acme GmbH",
            "EUR",
            new BigDecimal("1000.0000"),
            new BigDecimal("10000.0000"),
            true,
            Instant.now()
        );
        operating = new Account(
            UUID.randomUUID(), tenantId, "OP-001", "DE89370400440532013000", "Operating",
            AccountType.OPERATING, "EUR", new BigDecimal("25000.0000"), true, Instant.now()
        );
        clearing = new Account(
            UUID.randomUUID(), tenantId, "CLR-001", "DE44500105175407324931", "Clearing",
            AccountType.SETTLEMENT_CLEARING, "EUR", BigDecimal.ZERO, true, Instant.now()
        );

        lenient().when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        lenient().when(accountRepository.findByIdAndTenantId(operating.getId(), tenantId)).thenReturn(Optional.of(operating));
        lenient().when(accountRepository.findByTenantIdAndType(tenantId, AccountType.SETTLEMENT_CLEARING))
            .thenReturn(Optional.of(clearing));
        lenient().when(transferRepository.save(any(TransferRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(decisionRepository.save(any(ApprovalDecision.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void smallTransferRequiresSingleApprovalAndSettles() {
        when(transferRepository.findByTenantIdAndIdempotencyKey(tenantId, "k-small")).thenReturn(Optional.empty());
        when(transferRepository.sumAmountSince(eq(tenantId), any(), any())).thenReturn(BigDecimal.ZERO);

        TransferRequest created = service.initiateTransfer(
            tenantId,
            "alice@acme.de",
            "k-small",
            new TransferApprovalService.InitiateTransferCommand(
                operating.getId(), "Supplier GmbH", "DE89370400440532013000", new BigDecimal("750.00"), "EUR", "Inv-101"
            )
        );
        assertThat(created.getRequiredApprovals()).isEqualTo((short) 1);
        assertThat(created.getStatus()).isEqualTo(TransferStatus.PENDING_APPROVAL);

        when(transferRepository.findByIdAndTenantId(created.getId(), tenantId)).thenReturn(Optional.of(created));
        JournalEntry fakeEntry = new JournalEntry(
            UUID.randomUUID(), tenantId, "SEPA_TRANSFER", created.getId().toString(),
            "desc", "settle-" + created.getId(), "EUR", "bob@acme.de", Instant.now()
        );
        when(ledgerService.postJournalEntry(eq(tenantId), eq("SEPA_TRANSFER"), any(), any(), any(), eq("EUR"), eq("bob@acme.de"), any()))
            .thenReturn(new DoubleEntryLedgerService.PostedJournalResult(fakeEntry, List.of()));

        TransferRequest settled = service.approveTransfer(
            tenantId, created.getId(), "bob@acme.de", Set.of("MANAGER"), "Looks good"
        );
        assertThat(settled.getStatus()).isEqualTo(TransferStatus.SETTLED);
        assertThat(settled.getJournalEntryId()).isEqualTo(fakeEntry.getId());
    }

    @Test
    void largeTransferRequiresManagerThenDistinctFinanceAdmin() {
        TransferRequest transfer = new TransferRequest(
            UUID.randomUUID(), tenantId, operating.getId(), "Big Vendor AG", "DE89370400440532013000",
            new BigDecimal("2500.0000"), "EUR", "Q4 Server", (short) 2, "k-big", "alice@acme.de", Instant.now()
        );
        when(transferRepository.findByIdAndTenantId(transfer.getId(), tenantId)).thenReturn(Optional.of(transfer));

        // Step 1: Manager approves -> MANAGER_APPROVED
        TransferRequest step1 = service.approveTransfer(
            tenantId, transfer.getId(), "bob@acme.de", Set.of("MANAGER"), "Approved L1"
        );
        assertThat(step1.getStatus()).isEqualTo(TransferStatus.MANAGER_APPROVED);
        assertThat(step1.getApprovalsReceived()).isEqualTo((short) 1);

        // Same person cannot perform Step 2 even if they hold both roles
        assertThatThrownBy(() -> service.approveTransfer(
            tenantId, transfer.getId(), "bob@acme.de", Set.of("MANAGER", "FINANCE_ADMIN"), "Self L2"
        ))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("different person");

        // Step 2: Distinct Finance Admin settles
        JournalEntry fakeEntry = new JournalEntry(
            UUID.randomUUID(), tenantId, "SEPA_TRANSFER", transfer.getId().toString(),
            "desc", "settle-" + transfer.getId(), "EUR", "clara@acme.de", Instant.now()
        );
        when(ledgerService.postJournalEntry(eq(tenantId), eq("SEPA_TRANSFER"), any(), any(), any(), eq("EUR"), eq("clara@acme.de"), any()))
            .thenReturn(new DoubleEntryLedgerService.PostedJournalResult(fakeEntry, List.of()));

        TransferRequest settled = service.approveTransfer(
            tenantId, transfer.getId(), "clara@acme.de", Set.of("FINANCE_ADMIN"), "Final release"
        );
        assertThat(settled.getStatus()).isEqualTo(TransferStatus.SETTLED);
        assertThat(settled.getApprovalsReceived()).isEqualTo((short) 2);
    }

    @Test
    void enforcesFourEyesSelfApprovalBlock() {
        TransferRequest transfer = new TransferRequest(
            UUID.randomUUID(), tenantId, operating.getId(), "Self Inc", "DE89370400440532013000",
            new BigDecimal("500.0000"), "EUR", "Self", (short) 1, "k-self", "alice@acme.de", Instant.now()
        );
        when(transferRepository.findByIdAndTenantId(transfer.getId(), tenantId)).thenReturn(Optional.of(transfer));

        assertThatThrownBy(() -> service.approveTransfer(
            tenantId, transfer.getId(), "alice@acme.de", Set.of("MANAGER"), "Approving myself"
        ))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("Vier-Augen-Prinzip");
    }

    @Test
    void blocksEmployeeFromApproving() {
        TransferRequest transfer = new TransferRequest(
            UUID.randomUUID(), tenantId, operating.getId(), "Vendor", "DE89370400440532013000",
            new BigDecimal("200.0000"), "EUR", "Inv", (short) 1, "k-emp", "alice@acme.de", Instant.now()
        );
        when(transferRepository.findByIdAndTenantId(transfer.getId(), tenantId)).thenReturn(Optional.of(transfer));

        assertThatThrownBy(() -> service.approveTransfer(
            tenantId, transfer.getId(), "dave@acme.de", Set.of("EMPLOYEE"), "Trying"
        )).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void blocksTransferExceedingDailyLimit() {
        when(transferRepository.findByTenantIdAndIdempotencyKey(tenantId, "k-limit")).thenReturn(Optional.empty());
        when(transferRepository.sumAmountSince(eq(tenantId), any(), any())).thenReturn(new BigDecimal("9500.0000"));

        assertThatThrownBy(() -> service.initiateTransfer(
            tenantId,
            "alice@acme.de",
            "k-limit",
            new TransferApprovalService.InitiateTransferCommand(
                operating.getId(), "Vendor", "DE89370400440532013000", new BigDecimal("600.00"), "EUR", "Over limit"
            )
        ))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("daily limit");
    }
}
