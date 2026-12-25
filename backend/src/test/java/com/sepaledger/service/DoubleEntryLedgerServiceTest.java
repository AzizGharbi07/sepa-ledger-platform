package com.sepaledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sepaledger.common.DomainValidationException;
import com.sepaledger.common.InsufficientFundsException;
import com.sepaledger.common.ResourceNotFoundException;
import com.sepaledger.domain.Account;
import com.sepaledger.domain.AccountType;
import com.sepaledger.domain.JournalEntry;
import com.sepaledger.domain.LedgerPosting;
import com.sepaledger.domain.PostingDirection;
import com.sepaledger.repository.AccountRepository;
import com.sepaledger.repository.JournalEntryRepository;
import com.sepaledger.repository.LedgerPostingRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DoubleEntryLedgerServiceTest {

    @Mock
    private AccountRepository accountRepository;
    @Mock
    private JournalEntryRepository journalEntryRepository;
    @Mock
    private LedgerPostingRepository ledgerPostingRepository;

    private DoubleEntryLedgerService service;
    private UUID tenantId;
    private Account operating;
    private Account clearing;

    @BeforeEach
    void setUp() {
        service = new DoubleEntryLedgerService(accountRepository, journalEntryRepository, ledgerPostingRepository);
        tenantId = UUID.randomUUID();
        operating = new Account(
            UUID.randomUUID(), tenantId, "OP-001", "DE89370400440532013000", "Operating",
            AccountType.OPERATING, "EUR", new BigDecimal("5000.0000"), true, Instant.now()
        );
        clearing = new Account(
            UUID.randomUUID(), tenantId, "CLR-001", "DE44500105175407324931", "Clearing",
            AccountType.SETTLEMENT_CLEARING, "EUR", new BigDecimal("0.0000"), true, Instant.now()
        );

        lenient().when(journalEntryRepository.save(any(JournalEntry.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(accountRepository.save(any(Account.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(ledgerPostingRepository.save(any(LedgerPosting.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void postsBalancedEntryAndUpdatesBalances() {
        when(journalEntryRepository.findByTenantIdAndIdempotencyKey(tenantId, "idem-1")).thenReturn(Optional.empty());
        when(accountRepository.findByIdAndTenantId(operating.getId(), tenantId)).thenReturn(Optional.of(operating));
        when(accountRepository.findByIdAndTenantId(clearing.getId(), tenantId)).thenReturn(Optional.of(clearing));

        var result = service.postJournalEntry(
            tenantId,
            "SEPA_TRANSFER",
            "ref-1",
            "Vendor payout",
            "idem-1",
            "EUR",
            "manager@acme.de",
            List.of(
                new DoubleEntryLedgerService.PostingLeg(clearing.getId(), PostingDirection.DEBIT, new BigDecimal("1250.50")),
                new DoubleEntryLedgerService.PostingLeg(operating.getId(), PostingDirection.CREDIT, new BigDecimal("1250.50"))
            )
        );

        assertThat(result.postings()).hasSize(2);
        assertThat(operating.getBalance()).isEqualByComparingTo("3749.5000");
        assertThat(clearing.getBalance()).isEqualByComparingTo("1250.5000");
    }

    @Test
    void rejectsUnbalancedEntry() {
        when(journalEntryRepository.findByTenantIdAndIdempotencyKey(tenantId, "idem-bad")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.postJournalEntry(
            tenantId,
            "MANUAL",
            "ref-bad",
            "Unbalanced",
            "idem-bad",
            "EUR",
            "admin@acme.de",
            List.of(
                new DoubleEntryLedgerService.PostingLeg(clearing.getId(), PostingDirection.DEBIT, new BigDecimal("100.00")),
                new DoubleEntryLedgerService.PostingLeg(operating.getId(), PostingDirection.CREDIT, new BigDecimal("99.99"))
            )
        ))
            .isInstanceOf(DomainValidationException.class)
            .hasMessageContaining("must equal credits");

        verify(journalEntryRepository, never()).save(any());
    }

    @Test
    void rejectsOverdraftOnOperatingAccount() {
        when(journalEntryRepository.findByTenantIdAndIdempotencyKey(tenantId, "idem-od")).thenReturn(Optional.empty());
        when(accountRepository.findByIdAndTenantId(operating.getId(), tenantId)).thenReturn(Optional.of(operating));
        when(accountRepository.findByIdAndTenantId(clearing.getId(), tenantId)).thenReturn(Optional.of(clearing));

        assertThatThrownBy(() -> service.postJournalEntry(
            tenantId,
            "SEPA_TRANSFER",
            "ref-od",
            "Too large",
            "idem-od",
            "EUR",
            "manager@acme.de",
            List.of(
                new DoubleEntryLedgerService.PostingLeg(clearing.getId(), PostingDirection.DEBIT, new BigDecimal("6000.00")),
                new DoubleEntryLedgerService.PostingLeg(operating.getId(), PostingDirection.CREDIT, new BigDecimal("6000.00"))
            )
        )).isInstanceOf(InsufficientFundsException.class);
    }

    @Test
    void rejectsAccountFromAnotherTenant() {
        when(journalEntryRepository.findByTenantIdAndIdempotencyKey(tenantId, "idem-xt")).thenReturn(Optional.empty());
        when(accountRepository.findByIdAndTenantId(clearing.getId(), tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.postJournalEntry(
            tenantId,
            "SEPA_TRANSFER",
            "ref-xt",
            "Cross tenant",
            "idem-xt",
            "EUR",
            "manager@acme.de",
            List.of(
                new DoubleEntryLedgerService.PostingLeg(clearing.getId(), PostingDirection.DEBIT, new BigDecimal("10.00")),
                new DoubleEntryLedgerService.PostingLeg(operating.getId(), PostingDirection.CREDIT, new BigDecimal("10.00"))
            )
        )).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void reconcilesBalancedTenantLedger() {
        when(ledgerPostingRepository.sumByTenantAndDirection(tenantId, PostingDirection.DEBIT))
            .thenReturn(new BigDecimal("150000.0000"));
        when(ledgerPostingRepository.sumByTenantAndDirection(tenantId, PostingDirection.CREDIT))
            .thenReturn(new BigDecimal("150000.0000"));
        when(journalEntryRepository.countByTenantId(tenantId)).thenReturn(3L);
        when(ledgerPostingRepository.countByTenantId(tenantId)).thenReturn(6L);

        var report = service.reconcileTenantLedger(tenantId, "EUR");
        assertThat(report.balanced()).isTrue();
        assertThat(report.difference()).isEqualByComparingTo("0.0000");
        assertThat(report.journalEntryCount()).isEqualTo(3L);
    }
}
