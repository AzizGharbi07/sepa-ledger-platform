-- V2: SEPA transfer requests and four-eyes approval decision history.

CREATE TABLE transfer_requests (
    id                  UUID            PRIMARY KEY,
    tenant_id           UUID            NOT NULL REFERENCES tenants (id),
    source_account_id   UUID            NOT NULL REFERENCES accounts (id),
    beneficiary_name    VARCHAR(140)    NOT NULL,
    beneficiary_iban    VARCHAR(34)     NOT NULL,
    amount              NUMERIC(19, 4)  NOT NULL CHECK (amount > 0),
    currency            CHAR(3)         NOT NULL DEFAULT 'EUR',
    remittance_info     VARCHAR(140),
    status              VARCHAR(32)     NOT NULL CHECK (
                            status IN ('PENDING_APPROVAL', 'MANAGER_APPROVED', 'SETTLED', 'REJECTED', 'CANCELLED')
                        ),
    required_approvals  SMALLINT        NOT NULL CHECK (required_approvals IN (1, 2)),
    approvals_received  SMALLINT        NOT NULL DEFAULT 0 CHECK (approvals_received >= 0 AND approvals_received <= 2),
    idempotency_key     VARCHAR(128)    NOT NULL,
    requested_by        VARCHAR(128)    NOT NULL,
    manager_approved_by VARCHAR(128),
    manager_approved_at TIMESTAMPTZ,
    finance_approved_by VARCHAR(128),
    finance_approved_at TIMESTAMPTZ,
    rejected_by         VARCHAR(128),
    rejected_at         TIMESTAMPTZ,
    rejection_reason    VARCHAR(255),
    settled_at          TIMESTAMPTZ,
    journal_entry_id    UUID            REFERENCES journal_entries (id),
    version             BIGINT          NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_transfer_requests_tenant_idemp UNIQUE (tenant_id, idempotency_key)
);

CREATE INDEX idx_transfer_requests_tenant_status ON transfer_requests (tenant_id, status, created_at DESC);
CREATE INDEX idx_transfer_requests_tenant_daily ON transfer_requests (tenant_id, created_at DESC)
    WHERE status IN ('PENDING_APPROVAL', 'MANAGER_APPROVED', 'SETTLED');

CREATE TABLE approval_decisions (
    id                  UUID            PRIMARY KEY,
    tenant_id           UUID            NOT NULL REFERENCES tenants (id),
    transfer_request_id UUID            NOT NULL REFERENCES transfer_requests (id),
    actor_id            VARCHAR(128)    NOT NULL,
    actor_role          VARCHAR(40)     NOT NULL,
    decision            VARCHAR(16)     NOT NULL CHECK (decision IN ('APPROVE', 'REJECT', 'CANCEL')),
    comment             VARCHAR(255),
    decided_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_approval_decisions_transfer ON approval_decisions (transfer_request_id, decided_at ASC);
