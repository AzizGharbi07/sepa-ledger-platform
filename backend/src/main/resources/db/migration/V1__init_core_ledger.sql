-- V1: Core multi-tenant double-entry ledger schema with deferrable balance enforcement trigger.

CREATE TABLE tenants (
    id                      UUID            PRIMARY KEY,
    slug                    VARCHAR(64)     NOT NULL UNIQUE,
    name                    VARCHAR(160)    NOT NULL,
    default_currency        CHAR(3)         NOT NULL DEFAULT 'EUR',
    dual_approval_threshold NUMERIC(19, 4)  NOT NULL DEFAULT 1000.0000 CHECK (dual_approval_threshold >= 0),
    daily_transfer_limit    NUMERIC(19, 4)  NOT NULL DEFAULT 50000.0000 CHECK (daily_transfer_limit > 0),
    active                  BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at              TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

CREATE TABLE accounts (
    id              UUID            PRIMARY KEY,
    tenant_id       UUID            NOT NULL REFERENCES tenants (id),
    account_number  VARCHAR(34)     NOT NULL,
    iban            VARCHAR(34)     NOT NULL,
    name            VARCHAR(160)    NOT NULL,
    type            VARCHAR(32)     NOT NULL CHECK (type IN ('OPERATING', 'SETTLEMENT_CLEARING', 'EQUITY_FUNDING', 'FEE_REVENUE')),
    currency        CHAR(3)         NOT NULL DEFAULT 'EUR',
    balance         NUMERIC(19, 4)  NOT NULL DEFAULT 0.0000,
    version         BIGINT          NOT NULL DEFAULT 0,
    active          BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_accounts_tenant_number UNIQUE (tenant_id, account_number),
    CONSTRAINT uq_accounts_tenant_iban UNIQUE (tenant_id, iban)
);

CREATE INDEX idx_accounts_tenant_type ON accounts (tenant_id, type);

CREATE TABLE journal_entries (
    id              UUID            PRIMARY KEY,
    tenant_id       UUID            NOT NULL REFERENCES tenants (id),
    reference_type  VARCHAR(40)     NOT NULL,
    reference_id    VARCHAR(100)    NOT NULL,
    description     VARCHAR(255)    NOT NULL,
    idempotency_key VARCHAR(128)    NOT NULL,
    currency        CHAR(3)         NOT NULL DEFAULT 'EUR',
    posted_by       VARCHAR(128)    NOT NULL,
    posted_at       TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_journal_entries_tenant_idemp UNIQUE (tenant_id, idempotency_key)
);

CREATE INDEX idx_journal_entries_tenant_posted ON journal_entries (tenant_id, posted_at DESC);
CREATE INDEX idx_journal_entries_reference ON journal_entries (tenant_id, reference_type, reference_id);

CREATE TABLE ledger_postings (
    id                  UUID            PRIMARY KEY,
    tenant_id           UUID            NOT NULL REFERENCES tenants (id),
    journal_entry_id    UUID            NOT NULL REFERENCES journal_entries (id),
    account_id          UUID            NOT NULL REFERENCES accounts (id),
    direction           VARCHAR(6)      NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount              NUMERIC(19, 4)  NOT NULL CHECK (amount > 0),
    balance_after       NUMERIC(19, 4)  NOT NULL,
    created_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ledger_postings_entry ON ledger_postings (journal_entry_id);
CREATE INDEX idx_ledger_postings_account_created ON ledger_postings (tenant_id, account_id, created_at DESC);

-- Deferrable constraint trigger enforcing the fundamental double-entry invariant at COMMIT time:
-- every journal entry must have at least 2 postings and SUM(DEBIT) == SUM(CREDIT).
CREATE OR REPLACE FUNCTION verify_balanced_journal_entry()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    v_entry_id      UUID;
    v_posting_count BIGINT;
    v_debit_total   NUMERIC(19, 4);
    v_credit_total  NUMERIC(19, 4);
BEGIN
    v_entry_id := COALESCE(NEW.journal_entry_id, OLD.journal_entry_id);

    SELECT
        COUNT(*),
        COALESCE(SUM(CASE WHEN direction = 'DEBIT' THEN amount ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE 0 END), 0)
    INTO v_posting_count, v_debit_total, v_credit_total
    FROM ledger_postings
    WHERE journal_entry_id = v_entry_id;

    IF v_posting_count < 2 THEN
        RAISE EXCEPTION 'Double-entry violation for journal_entry %: requires at least 2 postings (found %)',
            v_entry_id, v_posting_count
            USING ERRCODE = 'check_violation';
    END IF;

    IF v_debit_total <> v_credit_total THEN
        RAISE EXCEPTION 'Double-entry imbalance for journal_entry %: debits (%) <> credits (%)',
            v_entry_id, v_debit_total, v_credit_total
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER trg_verify_balanced_journal_entry
AFTER INSERT OR UPDATE OR DELETE ON ledger_postings
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW
EXECUTE FUNCTION verify_balanced_journal_entry();
