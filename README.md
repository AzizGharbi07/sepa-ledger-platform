# Event-Driven SEPA Ledger & Multi-Tenant Approval Platform (`v1.0.0`)

[![CI](https://github.com/AzizGharbi07/sepa-ledger-platform/actions/workflows/ci.yml/badge.svg)](https://github.com/AzizGharbi07/sepa-ledger-platform/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.16-6DB33F?logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white)
![Kafka](https://img.shields.io/badge/Apache%20Kafka-KRaft-231F20?logo=apachekafka&logoColor=white)
![Keycloak](https://img.shields.io/badge/Keycloak-26%20OIDC-4D4D4D?logo=keycloak&logoColor=white)
![Angular](https://img.shields.io/badge/Angular-19-DD0031?logo=angular&logoColor=white)

A production-structured **Enterprise SEPA Treasury, Double-Entry Accounting & Four-Eyes Approval Platform** built with **Java 21 / Spring Boot 3.5**, **PostgreSQL 16 + Flyway**, **Redis 7**, **Apache Kafka (Transactional Outbox)**, **OAuth2 / OIDC (Keycloak)**, **Testcontainers**, and an **Angular 19** corporate workbench.

---

## Problem Statement

Corporate payment and FinTech backends in Europe fail under real-world pressure when they omit core financial invariants:

1. **Broken balance math:** Single-column balance updates (`balance -= amount`) silently drift, lose audit history, or allow negative balances under concurrent retries.
2. **Duplicate transfers on retry:** Network timeouts trigger double payouts without atomic `Idempotency-Key` locking and payload-hash validation.
3. **Weak internal controls:** Missing **Vier-Augen-Prinzip** (four-eyes principle) lets a single compromised user both initiate and release high-value SEPA transfers.
4. **Lost or duplicated events:** Publishing to Kafka directly inside an HTTP handler causes dual-write inconsistencies whenever the DB commits and the broker call fails (or vice versa).
5. **Cross-tenant data leaks:** Relying on client-supplied tenant headers exposes other companies' accounts and IBANs.

This platform solves every one of those gaps with **database-enforced double-entry accounting**, **strict JWT-derived multi-tenancy**, **Redis + PostgreSQL idempotency**, **optimistic locking**, **Transactional Outbox + idempotent Kafka consumers**, **HMAC-SHA256 webhooks**, and **GDPR IBAN masking** — verified on every PR against real **PostgreSQL 16 + Redis 7 + Kafka Testcontainers**.

---

## System Architecture

```mermaid
flowchart LR
    UI["Angular 19 Corporate UI\n(Nginx Reverse Proxy)"] --> SEC["Spring Security OAuth2\nRS256 JWT · RBAC · Rate Limit"]
    SEC --> API["REST Controllers\n(RFC 7807 ProblemDetail + X-Request-ID)"]
    API --> IDEMP["Redis 7\nIdempotency Lock & Replay Cache\nPer-Tenant Rate Limiting"]
    API --> SVC["DoubleEntryLedgerService\nTransferApprovalService (Vier-Augen)"]
    SVC --> PG[("PostgreSQL 16 (Flyway V1-V3)\nDeferrable Balance Trigger\n@Version Optimistic Locking")]
    SVC --> OUTBOX["outbox_events\n(Same ACID Transaction)"]
    OUTBOX -->|"FOR UPDATE SKIP LOCKED"| KAFKA["Apache Kafka (KRaft)\nsepa.transfers.events\nsepa.ledger.events"]
    KAFKA --> CONS["Idempotent Consumer\n(processed_events PK dedup)"]
    CONS --> AUDIT[("audit_logs\n(GDPR Masked IBANs)")]
    CONS --> WH["HMAC-SHA256 Webhook\nDispatcher & Delivery Log"]
    API -. "Actuator /metrics" .-> PROM["Prometheus + Grafana\n(--profile observability)"]
    SEC -. "JWK validation" .-> KC["Keycloak 26 OIDC\n(--profile keycloak)"]
```

## SEPA Approval & Settlement State Machine

```mermaid
stateDiagram-v2
    [*] --> PENDING_APPROVAL : Employee initiates (Idempotency-Key)

    PENDING_APPROVAL --> SETTLED : Single-tier (<= threshold)\nManager or Finance Admin (!initiator)
    PENDING_APPROVAL --> MANAGER_APPROVED : Dual-tier (> threshold)\nManager (!initiator)
    MANAGER_APPROVED --> SETTLED : Finance Admin\n(!initiator & !managerApprover)

    PENDING_APPROVAL --> REJECTED : Manager / Finance Admin
    MANAGER_APPROVED --> REJECTED : Manager / Finance Admin
    PENDING_APPROVAL --> CANCELLED : Initiator / Finance Admin

    SETTLED --> [*]
    REJECTED --> [*]
    CANCELLED --> [*]
```

---

## Financial & Security Guarantees

| Guarantee | Mechanism |
| --- | --- |
| **Balanced Double-Entry Ledger** | PostgreSQL `DEFERRABLE INITIALLY DEFERRED` constraint trigger (`trg_verify_balanced_journal_entry`) aborts any transaction where `COUNT(*) < 2` or `SUM(DEBIT) <> SUM(CREDIT)`. |
| **Accounting Sign Convention** | `OPERATING` & `SETTLEMENT_CLEARING` are debit-normal (asset/outflow); `EQUITY_FUNDING` & `FEE_REVENUE` are credit-normal. Opening `DEBIT OPERATING / CREDIT EQUITY`; settlement `DEBIT SETTLEMENT_CLEARING / CREDIT OPERATING`. |
| **Zero Overdrafts Under Concurrency** | JPA `@Version` optimistic locking on `accounts` & `transfer_requests` rejects racing debits with RFC 7807 `409 Conflict` (`CONCURRENT_MODIFICATION`). |
| **Vier-Augen-Prinzip (Four-Eyes)** | Transfers above a tenant's `dual_approval_threshold` require `MANAGER` (L1) followed by a **distinct** `FINANCE_ADMIN` (L2). Initiators can never approve their own transfers (`409 FOUR_EYES_VIOLATION`). |
| **Multi-Tenant JWT Isolation** | `TenantContext` reads `tenant_id`, `sub`, and roles exclusively from verified RS256/OIDC JWT claims — spoofed headers are ignored. Cross-tenant IDs return `404 Not Found`. |
| **Two-Layer Idempotency** | Redis SHA-256 payload check + atomic `SET NX EX` lock + 24h replay cache (`X-Idempotency-Replayed: true`), backed by PostgreSQL `UNIQUE(tenant_id, idempotency_key)`. |
| **Per-Tenant Rate Limiting** | Redis `INCR + EXPIRE` fixed-window limiter returning `429 Too Many Requests` (`RATE_LIMIT_EXCEEDED`) with `X-RateLimit-*` headers. |
| **Transactional Outbox & Dedup** | Events persist in `outbox_events` inside the ledger commit, relay via `FOR UPDATE SKIP LOCKED` to Kafka, and deduplicate via `processed_events(event_id, consumer_group)` `ON CONFLICT DO NOTHING`. |
| **GDPR & Webhook Security** | Audit summaries and API views mask IBANs (`DE89 **** **** **** **30 00`) and redact emails. Webhooks carry constant-time verified `HMAC-SHA256` (`X-SEPA-Signature`) + timestamp headers. |
| **Least-Privilege Roles** | `docker/postgres/01_init_roles.sql` provisions `sepa_app` (DML-only) and `sepa_ro` (read-only auditor) alongside Flyway owner `sepa_admin`. |

---

## Measured Testcontainers Benchmark & Verification Results

Measured directly in GitHub Actions CI (`ubuntu-latest`, Java 21 Temurin) by [`LedgerConcurrencyBenchmarkIT`](backend/src/test/java/com/sepaledger/integration/LedgerConcurrencyBenchmarkIT.java) against real **PostgreSQL 16 + Redis 7 + Apache Kafka KRaft** containers:

| Workload (`8` concurrent threads) | Measured Result | Latency (`p50` / `p95`) |
| --- | --- | --- |
| Unique transfer creation (`50` transfers) | `50/50` created (`15.82 req/s` overall end-to-end window\*) | `75 ms` / `99 ms` |
| **Redis idempotency replays (`50` duplicate keys)** | **`50/50` replayed (`210.88 req/s`)** | **`37 ms` / `47 ms`** |
| **Concurrent settlements on 1 hot account (`50` tx)** | **`50/50` settled (`20.62 tx/s`, `189` `@Version` retries)** | **`272 ms` / `827 ms`** |
| Transactional outbox drain & audit log | `0` pending outbox rows (`100` recent audit entries) | — |
| **Final `SUM(DEBIT) == SUM(CREDIT)` invariant** | **`BALANCED` (`255,000.00 EUR` Dr = `255,000.00 EUR` Cr)** | — |

*\*Measured in GitHub Actions run [`51776426521`](https://github.com/AzizGharbi07/sepa-ledger-platform/actions/runs/51776426521) (`9/9` Testcontainers ITs passing in `1m0s`); the `create_transfers` wall-clock window spanned all three phases combined, while `p50`/`p95` reflect Phase 1 per-request latency.*

> **Real contention issue caught by benchmark CI:** On the first run, 8 threads hammering the single `OPERATING` account row with a fixed `10 ms` sleep and `20`-attempt cap settled `46/50` transfers due to optimistic-lock thundering-herd starvation (while preserving `ledger_balanced=true` with zero overdrafts). Switching client retry backoff to randomized jitter (`5–40 ms`, `60` max attempts) achieved `50/50` settled transfers with zero lost updates.

Run locally against Docker Compose using the zero-dependency load test:

```bash
python3 scripts/load_test.py --base-url http://localhost:8080 --requests 40 --concurrency 8
```

---

## Quickstart

### Option A: One-Command Docker Compose

```bash
cp .env.example .env

# Core stack: PostgreSQL 16 + Redis 7 + Kafka (KRaft) + Spring Boot API + Angular 19 UI
docker compose up --build -d

# Optional: include Keycloak 26 Identity Provider (pre-imported sepa-ledger realm)
docker compose --profile keycloak up -d

# Optional: include Prometheus (:9090) & Grafana (:3000) observability stack
docker compose --profile observability up -d
```

Open:
- **Angular 19 Corporate Workbench:** `http://localhost:4200`
- **Spring Boot Swagger UI / OpenAPI:** `http://localhost:8080/swagger-ui.html`
- **Prometheus Metrics:** `http://localhost:8080/actuator/prometheus`
- **Keycloak Admin (`--profile keycloak`):** `http://localhost:8180` (`admin` / `change-me-local`)
- **Grafana (`--profile observability`):** `http://localhost:3000` (`admin` / `change-me-local`)

### Option B: Local Verification & Tests

```bash
# Backend Checkstyle + Unit Tests (no Docker required)
cd backend
./mvnw -B checkstyle:check test

# Backend Testcontainers Integration Suite (requires Docker)
./mvnw -B verify -Pintegration-tests -DskipUTs=true

# Frontend Typecheck, Vitest & Production Build
cd ../frontend
npm ci
npm run typecheck
npm test
npm run build
```

---

## REST API Reference & `curl` Walkthrough

| Method | Endpoint | Auth / Role | Purpose |
| --- | --- | --- | --- |
| `POST` | `/api/v1/auth/dev-token` | Public (`local-jwt` only) | Issue signed RS256 JWT for a demo tenant/persona |
| `GET` | `/api/v1/tenants/me` | Authenticated | Active tenant policy, limits & caller roles |
| `GET` / `POST` | `/api/v1/accounts` | Auth / `FINANCE_ADMIN` | List or create tenant GL accounts |
| `GET` | `/api/v1/ledger/entries` | Authenticated | Immutable double-entry journal entries & postings |
| `GET` | `/api/v1/ledger/reconciliation` | Authenticated | Live `SUM(DEBIT) == SUM(CREDIT)` proof |
| `POST` | `/api/v1/transfers` | Authenticated + `Idempotency-Key` | Create idempotent SEPA transfer request |
| `POST` | `/api/v1/transfers/{id}/approve` | `MANAGER` / `FINANCE_ADMIN` | Four-eyes approval & settlement |
| `POST` | `/api/v1/transfers/{id}/reject` | `MANAGER` / `FINANCE_ADMIN` | Reject pending transfer |
| `POST` | `/api/v1/transfers/{id}/cancel` | Initiator / `FINANCE_ADMIN` | Cancel pending transfer |
| `GET` | `/api/v1/audit-logs` | Authenticated | PII-masked Kafka audit log entries |
| `GET` | `/api/v1/outbox/stats` | Authenticated | Transactional outbox `PENDING`/`PUBLISHED`/`FAILED` counts |
| `GET` / `POST` | `/api/v1/webhooks` | Auth / `FINANCE_ADMIN` | Manage HMAC-SHA256 webhook subscriptions |
| `GET` | `/api/v1/webhooks/deliveries` | Authenticated | Webhook delivery status & signature audit |

```bash
# 1. Obtain RS256 JWT for Alice (Employee, Acme Robotics GmbH)
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/dev-token \
  -H "Content-Type: application/json" \
  -d '{"tenantSlug":"acme-gmbh","userId":"alice@acme.de","roles":["EMPLOYEE"]}' | jq -r .accessToken)

# 2. Fetch Acme's OPERATING account ID
ACC=$(curl -s http://localhost:8080/api/v1/accounts \
  -H "Authorization: Bearer $TOKEN" | jq -r '.[] | select(.type=="OPERATING") | .id')

# 3. Submit transfer (and replay the same Idempotency-Key to observe X-Idempotency-Replayed: true)
curl -i -X POST http://localhost:8080/api/v1/transfers \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: demo-key-001" \
  -d "{\"sourceAccountId\":\"$ACC\",\"beneficiaryName\":\"Darmstadt Cloud GmbH\",\"beneficiaryIban\":\"DE89370400440532013000\",\"amount\":2500.00,\"currency\":\"EUR\",\"remittanceInfo\":\"INV-42\"}"

# 4. Verify mathematical reconciliation proof
curl -s http://localhost:8080/api/v1/ledger/reconciliation \
  -H "Authorization: Bearer $TOKEN" | jq
```

---

## Tech Choices & Tradeoffs

| Choice | Why | Tradeoff |
| --- | --- | --- |
| **PostgreSQL Deferrable Constraint Trigger** | Makes unbalanced ledger entries impossible even for raw SQL bugs or future services. | Slight per-commit trigger check overhead, negligible next to financial integrity. |
| **Explicit Java 21 Domain Classes (no Lombok)** | Zero annotation-processor friction across JDK 21/24, Checkstyle, and IDEs. | Slightly more lines for entities, crystal-clear stack traces and diffs. |
| **Dual-Mode Auth (`local-jwt` + Keycloak `oidc`)** | Full RS256 Bearer verification works out of the box locally/in CI while Keycloak 26 runs via `--profile keycloak` with dev endpoints auto-disabled. | Small config split between keypair generation and JWK URI lookup. |
| **Transactional Outbox (`SKIP LOCKED`)** | Eliminates dual-write anomalies without Kafka Connect/Debezium operational sprawl. | Sub-second polling latency (`500ms` default) vs CDC log tailing. |
| **Vitest for Angular 19 Unit Tests** | Runs pure TypeScript/service tests in `<1s` without headless Chromium overhead in CI. | DOM-level component specs would require Angular TestBed / Playwright as a future extension. |

---

## Project Structure

```text
.
├── .github/workflows/ci.yml                 # Checkstyle/UTs, Testcontainers ITs, Angular CI, Docker Compose CI
├── backend/
│   ├── src/main/java/com/sepaledger/
│   │   ├── api/                             # Tenant, Account, Ledger, Transfer, Audit, Webhook controllers
│   │   ├── common/                          # IBAN MOD-97 validator, PII masker, RFC 7807 handler, Correlation ID
│   │   ├── domain/                          # JPA entities & enums (no Lombok, @Version locking)
│   │   ├── infra/redis/                     # IdempotencyService & TenantRateLimitFilter
│   │   ├── messaging/                       # OutboxRelayScheduler, Kafka consumer, HmacSigner, WebhookDispatcher
│   │   ├── repository/                      # Tenant-scoped JPA repos + SKIP LOCKED outbox query
│   │   ├── security/                        # Dual-mode RS256/Keycloak OIDC config, JwtTenantAuthConverter, TenantContext
│   │   └── service/                         # DoubleEntryLedgerService, TransferApprovalService, DemoDataSeeder
│   ├── src/main/resources/db/migration/     # Flyway V1-V3 (deferrable balance trigger, outbox, audit, webhooks)
│   ├── src/test/java/com/sepaledger/        # 31 unit tests + 9 Testcontainers ITs (incl. benchmark)
│   └── Dockerfile
├── frontend/                                # Angular 19 standalone UI + Vitest + Nginx reverse proxy
├── docker/
│   ├── keycloak/sepa-ledger-realm.json      # Pre-seeded realm, roles, tenant_id mappers & users
│   ├── observability/                       # Prometheus scrape config & Grafana datasource provisioning
│   └── postgres/01_init_roles.sql           # Least-privilege sepa_app & sepa_ro roles + keycloak DB
├── scripts/load_test.py                     # Standalone stdlib load & replay benchmark script
├── docker-compose.yml                       # Core stack + keycloak & observability profiles
└── .env.example
```

---

## Milestone Delivery History

- [x] **M1 (`v0.1.0`)**: Maven wrapper (Java 21 / Spring Boot 3.5.16), Flyway `V1`–`V3` schema with deferrable balance trigger, least-privilege Postgres roles, IBAN/PII utilities, Checkstyle & CI.
- [x] **M2 (`v0.2.0`)**: JPA domain model, tenant-scoped repositories (`SKIP LOCKED`), `DoubleEntryLedgerService`, `TransferApprovalService` (Vier-Augen-Prinzip), idempotent `DemoDataSeeder`, and unit tests.
- [x] **M3 (`v0.3.0`)**: Dual-mode RS256/Keycloak OIDC RBAC, Redis idempotency & rate limiting, Transactional Outbox Kafka relay, idempotent audit/HMAC webhook consumer, REST API, and Testcontainers CI suite.
- [x] **M4 (`v0.4.0`)**: Angular 19 corporate UI (Vitest + Nginx proxy), non-root Dockerfiles, Keycloak realm, Prometheus/Grafana profiles, `docker-compose.yml`, and 4-job CI pipeline.
- [x] **M5 (`v1.0.0`)**: `LedgerConcurrencyBenchmarkIT` (measured in CI), standalone `scripts/load_test.py`, version bump to `1.0.0`, and recruiter-ready documentation.
