package com.sepaledger.service;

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
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Enforces balanced double-entry accounting with tenant isolation and optimistic locking.
 *
 * <p>Balance sign conventions:
 * <ul>
 *   <li>Asset/outflow accounts ({@code OPERATING}, {@code SETTLEMENT_CLEARING}):
 *       DEBIT increases balance, CREDIT decreases balance.</li>
 *   <li>Equity/revenue counter-accounts ({@code EQUITY_FUNDING}, {@code FEE_REVENUE}):
 *       CREDIT increases balance, DEBIT decreases balance.</li>
 * </ul>
 */
@Service
public class DoubleEntryLedgerService {

    public static final int MONEY_SCALE = 4;

    private final AccountRepository accountRepository;
    private final JournalEntryRepository journalEntryRepository;
    private final LedgerPostingRepository ledgerPostingRepository;

    public DoubleEntryLedgerService(
        AccountRepository accountRepository,
        JournalEntryRepository journalEntryRepository,
        LedgerPostingRepository ledgerPostingRepository
    ) {
        this.accountRepository = accountRepository;
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerPostingRepository = ledgerPostingRepository;
    }

    public record PostingLeg(UUID accountId, PostingDirection direction, BigDecimal amount) {
    }

    public record PostedJournalResult(JournalEntry entry, List<LedgerPosting> postings) {
    }

    public record ReconciliationReport(
        UUID tenantId,
        String currency,
        long journalEntryCount,
        long postingCount,
        BigDecimal totalDebits,
        BigDecimal totalCredits,
        BigDecimal difference,
        boolean balanced,
        Instant checkedAt
    ) {
    }

    @Transactional
    public PostedJournalResult postJournalEntry(
        UUID tenantId,
        String referenceType,
        String referenceId,
        String description,
        String idempotencyKey,
        String currency,
        String postedBy,
        List<PostingLeg> legs
    ) {
        if (legs == null || legs.size() < 2) {
            throw new DomainValidationException(
                "INVALID_JOURNAL_LEGS",
                "Double-entry journal requires at least 2 posting legs"
            );
        }

        var existing = journalEntryRepository.findByTenantIdAndIdempotencyKey(tenantId, idempotencyKey);
        if (existing.isPresent()) {
            JournalEntry entry = existing.get();
            return new PostedJournalResult(
                entry,
                ledgerPostingRepository.findAllByJournalEntryIdOrderByCreatedAtAsc(entry.getId())
            );
        }

        BigDecimal debitTotal = BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        BigDecimal creditTotal = BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        List<PostingLeg> normalizedLegs = new ArrayList<>(legs.size());

        for (PostingLeg leg : legs) {
            if (leg.amount() == null || leg.amount().compareTo(BigDecimal.ZERO) <= 0) {
                throw new DomainValidationException("INVALID_AMOUNT", "Posting amount must be strictly positive");
            }
            BigDecimal scaled = normalizeAmount(leg.amount());
            normalizedLegs.add(new PostingLeg(leg.accountId(), leg.direction(), scaled));
            if (leg.direction() == PostingDirection.DEBIT) {
                debitTotal = debitTotal.add(scaled);
            } else {
                creditTotal = creditTotal.add(scaled);
            }
        }

        if (debitTotal.compareTo(creditTotal) != 0) {
            throw new DomainValidationException(
                "UNBALANCED_JOURNAL_ENTRY",
                "Journal entry debits (" + debitTotal + ") must equal credits (" + creditTotal + ")"
            );
        }

        Instant now = Instant.now();
        JournalEntry entry = new JournalEntry(
            UUID.randomUUID(),
            tenantId,
            referenceType,
            referenceId,
            description,
            idempotencyKey,
            currency,
            postedBy,
            now
        );
        journalEntryRepository.save(entry);

        List<LedgerPosting> postings = new ArrayList<>(normalizedLegs.size());
        for (PostingLeg leg : normalizedLegs) {
            Account account = accountRepository.findByIdAndTenantId(leg.accountId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException(
                    "ACCOUNT_NOT_FOUND",
                    "Account not found for tenant: " + leg.accountId()
                ));
            if (!account.isActive()) {
                throw new DomainValidationException("ACCOUNT_INACTIVE", "Account is inactive: " + account.getAccountNumber());
            }

            BigDecimal nextBalance = applyPosting(account, leg.direction(), leg.amount());
            if (account.getType() == AccountType.OPERATING && nextBalance.compareTo(BigDecimal.ZERO) < 0) {
                throw new InsufficientFundsException(
                    "Insufficient funds on operating account " + account.getAccountNumber()
                );
            }
            account.setBalance(nextBalance);
            accountRepository.save(account);

            LedgerPosting posting = new LedgerPosting(
                UUID.randomUUID(),
                tenantId,
                entry.getId(),
                account.getId(),
                leg.direction(),
                leg.amount(),
                nextBalance,
                now
            );
            postings.add(ledgerPostingRepository.save(posting));
        }

        return new PostedJournalResult(entry, postings);
    }

    @Transactional(readOnly = true)
    public ReconciliationReport reconcileTenantLedger(UUID tenantId, String currency) {
        BigDecimal debits = normalizeAmount(ledgerPostingRepository.sumByTenantAndDirection(tenantId, PostingDirection.DEBIT));
        BigDecimal credits = normalizeAmount(ledgerPostingRepository.sumByTenantAndDirection(tenantId, PostingDirection.CREDIT));
        BigDecimal diff = debits.subtract(credits);
        return new ReconciliationReport(
            tenantId,
            currency,
            journalEntryRepository.countByTenantId(tenantId),
            ledgerPostingRepository.countByTenantId(tenantId),
            debits,
            credits,
            diff,
            diff.compareTo(BigDecimal.ZERO) == 0,
            Instant.now()
        );
    }

    public static BigDecimal normalizeAmount(BigDecimal value) {
        return value.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
    }

    private BigDecimal applyPosting(Account account, PostingDirection direction, BigDecimal amount) {
        boolean isDebitIncrease = account.getType() == AccountType.OPERATING
            || account.getType() == AccountType.SETTLEMENT_CLEARING;
        if (direction == PostingDirection.DEBIT) {
            return isDebitIncrease ? account.getBalance().add(amount) : account.getBalance().subtract(amount);
        }
        return isDebitIncrease ? account.getBalance().subtract(amount) : account.getBalance().add(amount);
    }
}
