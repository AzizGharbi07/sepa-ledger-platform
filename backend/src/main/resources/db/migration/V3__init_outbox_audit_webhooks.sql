-- V3: Transactional Outbox, idempotent consumer deduplication, audit logs, and HMAC webhooks.

CREATE TABLE outbox_events (
    id              UUID            PRIMARY KEY,
    tenant_id       UUID            NOT NULL REFERENCES tenants (id),
    aggregate_type  VARCHAR(40)     NOT NULL,
    aggregate_id    UUID            NOT NULL,
    event_type      VARCHAR(64)     NOT NULL,
    topic           VARCHAR(128)    NOT NULL,
    payload         TEXT            NOT NULL,
    status          VARCHAR(16)     NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    retry_count     INTEGER         NOT NULL DEFAULT 0,
    last_error      VARCHAR(512),
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    published_at    TIMESTAMPTZ
);

CREATE INDEX idx_outbox_events_pending ON outbox_events (created_at ASC)
    WHERE status = 'PENDING';
CREATE INDEX idx_outbox_events_tenant_status ON outbox_events (tenant_id, status, created_at DESC);

CREATE TABLE processed_events (
    event_id        UUID            NOT NULL,
    consumer_group  VARCHAR(128)    NOT NULL,
    processed_at    TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    PRIMARY KEY (event_id, consumer_group)
);

CREATE TABLE audit_logs (
    id              UUID            PRIMARY KEY,
    tenant_id       UUID            NOT NULL REFERENCES tenants (id),
    event_id        UUID,
    event_type      VARCHAR(64)     NOT NULL,
    actor_id        VARCHAR(128)    NOT NULL,
    resource_type   VARCHAR(40)     NOT NULL,
    resource_id     VARCHAR(100)    NOT NULL,
    summary_masked  VARCHAR(512)    NOT NULL,
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_logs_tenant_created ON audit_logs (tenant_id, created_at DESC);

CREATE TABLE webhook_endpoints (
    id              UUID            PRIMARY KEY,
    tenant_id       UUID            NOT NULL REFERENCES tenants (id),
    target_url      VARCHAR(512)    NOT NULL,
    signing_secret  VARCHAR(128)    NOT NULL,
    description     VARCHAR(160),
    active          BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_webhook_endpoints_tenant_active ON webhook_endpoints (tenant_id, active);

CREATE TABLE webhook_deliveries (
    id              UUID            PRIMARY KEY,
    tenant_id       UUID            NOT NULL REFERENCES tenants (id),
    endpoint_id     UUID            NOT NULL REFERENCES webhook_endpoints (id),
    event_id        UUID            NOT NULL,
    event_type      VARCHAR(64)     NOT NULL,
    signature       VARCHAR(128)    NOT NULL,
    http_status     INTEGER,
    status          VARCHAR(16)     NOT NULL CHECK (status IN ('DELIVERED', 'FAILED')),
    error_message   VARCHAR(512),
    attempt_count   INTEGER         NOT NULL DEFAULT 1,
    delivered_at    TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_webhook_deliveries_tenant_time ON webhook_deliveries (tenant_id, delivered_at DESC);
