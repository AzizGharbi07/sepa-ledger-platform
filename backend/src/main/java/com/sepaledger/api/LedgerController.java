package com.sepaledger.api;

import com.sepaledger.domain.Account;
import com.sepaledger.domain.JournalEntry;
import com.sepaledger.domain.LedgerPosting;
import com.sepaledger.domain.PostingDirection;
import com.sepaledger.repository.AccountRepository;
import com.sepaledger.repository.JournalEntryRepository;
import com.sepaledger.repository.LedgerPostingRepository;
import com.sepaledger.security.TenantContext;
import com.sepaledger.service.DoubleEntryLedgerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
@Tag(name = "Ledger", description = "Immutable double-entry journal entries and reconciliation proofs")
public class LedgerController {

    private final JournalEntryRepository journalEntryRepository;
    private final LedgerPostingRepository ledgerPostingRepository;
    private final AccountRepository accountRepository;
    private final DoubleEntryLedgerService ledgerService;

    public LedgerController(
        JournalEntryRepository journalEntryRepository,
        LedgerPostingRepository ledgerPostingRepository,
        AccountRepository accountRepository,
        DoubleEntryLedgerService ledgerService
    ) {
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerPostingRepository = ledgerPostingRepository;
        this.accountRepository = accountRepository;
        this.ledgerService = ledgerService;
    }

    public record PostingView(
        UUID id,
        UUID accountId,
        String accountNumber,
        String accountName,
        PostingDirection direction,
        BigDecimal amount,
        BigDecimal balanceAfter
    ) {
    }

    public record JournalEntryView(
        UUID id,
        String referenceType,
        String referenceId,
        String description,
        String currency,
        String postedBy,
        Instant postedAt,
        List<PostingView> postings
    ) {
    }

    @GetMapping("/entries")
    @Operation(summary = "List immutable double-entry journal entries with debit/credit postings")
    public List<JournalEntryView> listJournalEntries() {
        var principal = TenantContext.current();
        Map<UUID, Account> accounts = accountRepository.findAllByTenantIdOrderByCreatedAtAsc(principal.tenantId()).stream()
            .collect(Collectors.toMap(Account::getId, acc -> acc));
        List<JournalEntry> entries = journalEntryRepository.findAllByTenantIdOrderByPostedAtDesc(principal.tenantId());
        Map<UUID, List<LedgerPosting>> postingsByEntry = ledgerPostingRepository
            .findAllByTenantIdOrderByCreatedAtDesc(principal.tenantId()).stream()
            .collect(Collectors.groupingBy(LedgerPosting::getJournalEntryId));

        return entries.stream()
            .map(entry -> new JournalEntryView(
                entry.getId(),
                entry.getReferenceType(),
                entry.getReferenceId(),
                entry.getDescription(),
                entry.getCurrency(),
                entry.getPostedBy(),
                entry.getPostedAt(),
                postingsByEntry.getOrDefault(entry.getId(), List.of()).stream()
                    .map(p -> {
                        Account acc = accounts.get(p.getAccountId());
                        return new PostingView(
                            p.getId(),
                            p.getAccountId(),
                            acc == null ? "" : acc.getAccountNumber(),
                            acc == null ? "" : acc.getName(),
                            p.getDirection(),
                            p.getAmount(),
                            p.getBalanceAfter()
                        );
                    })
                    .toList()
            ))
            .toList();
    }

    @GetMapping("/reconciliation")
    @Operation(summary = "Compute mathematical SUM(DEBIT) == SUM(CREDIT) reconciliation proof for the tenant")
    public DoubleEntryLedgerService.ReconciliationReport reconcile() {
        var principal = TenantContext.current();
        return ledgerService.reconcileTenantLedger(principal.tenantId(), "EUR");
    }
}
