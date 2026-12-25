package com.sepaledger.service;

import com.sepaledger.domain.Account;
import com.sepaledger.domain.AccountType;
import com.sepaledger.domain.PostingDirection;
import com.sepaledger.domain.Tenant;
import com.sepaledger.domain.WebhookEndpoint;
import com.sepaledger.repository.AccountRepository;
import com.sepaledger.repository.TenantRepository;
import com.sepaledger.repository.WebhookEndpointRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotently seeds two realistic German corporate tenants, opening balanced GL capital entries,
 * and a local HMAC webhook endpoint for demos and integration tests.
 */
@Component
@ConditionalOnProperty(name = "app.seed.enabled", havingValue = "true", matchIfMissing = true)
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    public static final UUID ACME_TENANT_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    public static final UUID RHEIN_TENANT_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private final TenantRepository tenantRepository;
    private final AccountRepository accountRepository;
    private final WebhookEndpointRepository webhookEndpointRepository;
    private final DoubleEntryLedgerService ledgerService;
    private final String webhookSinkUrl;

    public DemoDataSeeder(
        TenantRepository tenantRepository,
        AccountRepository accountRepository,
        WebhookEndpointRepository webhookEndpointRepository,
        DoubleEntryLedgerService ledgerService,
        @Value("${app.seed.webhook-sink-url:http://localhost:8080/api/v1/webhooks/sink}") String webhookSinkUrl
    ) {
        this.tenantRepository = tenantRepository;
        this.accountRepository = accountRepository;
        this.webhookEndpointRepository = webhookEndpointRepository;
        this.ledgerService = ledgerService;
        this.webhookSinkUrl = webhookSinkUrl;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seedTenant(
            ACME_TENANT_ID,
            "acme-gmbh",
            "Acme Robotics GmbH (Darmstadt)",
            "DE89370400440532013000",
            "DE44500105175407324931",
            "DE75512108001245126199",
            new BigDecimal("150000.0000"),
            new BigDecimal("1000.0000"),
            new BigDecimal("50000.0000"),
            "whsec_acme_demo_signing_key"
        );

        seedTenant(
            RHEIN_TENANT_ID,
            "rhein-fintech-ag",
            "Rhein-Main FinTech AG (Frankfurt)",
            "DE02120300000000202051",
            "DE02100100100006820101",
            "DE02500105170137075030",
            new BigDecimal("250000.0000"),
            new BigDecimal("2500.0000"),
            new BigDecimal("100000.0000"),
            "whsec_rhein_demo_signing_key"
        );

        log.info("Demo tenant seed check completed");
    }

    private void seedTenant(
        UUID tenantId,
        String slug,
        String name,
        String operatingIban,
        String clearingIban,
        String equityIban,
        BigDecimal openingCapital,
        BigDecimal dualApprovalThreshold,
        BigDecimal dailyLimit,
        String webhookSecret
    ) {
        Instant now = Instant.now();
        if (tenantRepository.findById(tenantId).isEmpty()) {
            tenantRepository.save(new Tenant(
                tenantId,
                slug,
                name,
                "EUR",
                dualApprovalThreshold,
                dailyLimit,
                true,
                now
            ));
        }

        Account operating = ensureAccount(
            tenantId,
            slug + "-OP-001",
            operatingIban,
            name + " Operating",
            AccountType.OPERATING,
            now
        );
        ensureAccount(
            tenantId,
            slug + "-CLR-001",
            clearingIban,
            name + " SEPA Clearing",
            AccountType.SETTLEMENT_CLEARING,
            now
        );
        Account equity = ensureAccount(
            tenantId,
            slug + "-EQ-001",
            equityIban,
            name + " Opening Capital",
            AccountType.EQUITY_FUNDING,
            now
        );

        ledgerService.postJournalEntry(
            tenantId,
            "OPENING_CAPITAL",
            slug,
            "Initial corporate treasury capitalization",
            "seed-opening-" + slug,
            "EUR",
            "system-seeder",
            List.of(
                new DoubleEntryLedgerService.PostingLeg(operating.getId(), PostingDirection.DEBIT, openingCapital),
                new DoubleEntryLedgerService.PostingLeg(equity.getId(), PostingDirection.CREDIT, openingCapital)
            )
        );

        if (webhookEndpointRepository.findByTenantIdAndTargetUrl(tenantId, webhookSinkUrl).isEmpty()) {
            webhookEndpointRepository.save(new WebhookEndpoint(
                UUID.randomUUID(),
                tenantId,
                webhookSinkUrl,
                webhookSecret,
                "Built-in HMAC verification sink",
                true,
                now
            ));
        }
    }

    private Account ensureAccount(
        UUID tenantId,
        String accountNumber,
        String iban,
        String name,
        AccountType type,
        Instant now
    ) {
        return accountRepository.findByTenantIdAndAccountNumber(tenantId, accountNumber)
            .orElseGet(() -> accountRepository.save(new Account(
                UUID.randomUUID(),
                tenantId,
                accountNumber,
                iban,
                name,
                type,
                "EUR",
                BigDecimal.ZERO.setScale(DoubleEntryLedgerService.MONEY_SCALE),
                true,
                now
            )));
    }
}
