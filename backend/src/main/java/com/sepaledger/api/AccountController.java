package com.sepaledger.api;

import com.sepaledger.common.ConflictException;
import com.sepaledger.common.IbanValidator;
import com.sepaledger.domain.Account;
import com.sepaledger.domain.AccountType;
import com.sepaledger.repository.AccountRepository;
import com.sepaledger.security.TenantContext;
import com.sepaledger.service.DoubleEntryLedgerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts")
@Tag(name = "Accounts", description = "Tenant treasury & GL accounts")
public class AccountController {

    private final AccountRepository accountRepository;

    public AccountController(AccountRepository accountRepository) {
        this.accountRepository = accountRepository;
    }

    public record AccountResponse(
        UUID id,
        String accountNumber,
        String iban,
        String name,
        AccountType type,
        String currency,
        BigDecimal balance,
        Long version,
        boolean active,
        Instant updatedAt
    ) {
        static AccountResponse from(Account account) {
            return new AccountResponse(
                account.getId(),
                account.getAccountNumber(),
                account.getIban(),
                account.getName(),
                account.getType(),
                account.getCurrency(),
                account.getBalance(),
                account.getVersion(),
                account.isActive(),
                account.getUpdatedAt()
            );
        }
    }

    public record CreateAccountRequest(
        @NotBlank(message = "accountNumber is required") String accountNumber,
        @NotBlank(message = "iban is required") String iban,
        @NotBlank(message = "name is required") String name,
        @NotNull(message = "type is required") AccountType type
    ) {
    }

    @GetMapping
    @Operation(summary = "List all accounts belonging to the authenticated tenant")
    public List<AccountResponse> listAccounts() {
        var principal = TenantContext.current();
        return accountRepository.findAllByTenantIdOrderByCreatedAtAsc(principal.tenantId()).stream()
            .map(AccountResponse::from)
            .toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('FINANCE_ADMIN')")
    @Operation(summary = "Create a new tenant GL account (FINANCE_ADMIN only)")
    public AccountResponse createAccount(@Valid @RequestBody CreateAccountRequest request) {
        var principal = TenantContext.current();
        if (accountRepository.findByTenantIdAndAccountNumber(principal.tenantId(), request.accountNumber().trim()).isPresent()) {
            throw new ConflictException("ACCOUNT_EXISTS", "Account number already exists for tenant");
        }
        String normalizedIban = IbanValidator.validateAndNormalize(request.iban());
        Account account = new Account(
            UUID.randomUUID(),
            principal.tenantId(),
            request.accountNumber().trim(),
            normalizedIban,
            request.name().trim(),
            request.type(),
            "EUR",
            BigDecimal.ZERO.setScale(DoubleEntryLedgerService.MONEY_SCALE),
            true,
            Instant.now()
        );
        return AccountResponse.from(accountRepository.save(account));
    }
}
