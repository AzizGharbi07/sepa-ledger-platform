-- Initialize least-privilege roles and Keycloak database for local PostgreSQL.
-- Flyway runs as the database owner (sepa_admin); runtime services use sepa_app (DML-only),
-- and auditors/reporting tools use sepa_ro (read-only).

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'sepa_app') THEN
        CREATE ROLE sepa_app WITH LOGIN PASSWORD 'sepa_app_password';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'sepa_ro') THEN
        CREATE ROLE sepa_ro WITH LOGIN PASSWORD 'sepa_ro_password';
    END IF;
END
$$;

GRANT CONNECT ON DATABASE sepa_ledger TO sepa_app, sepa_ro;
GRANT USAGE ON SCHEMA public TO sepa_app, sepa_ro;

ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO sepa_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO sepa_app;

ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT SELECT ON TABLES TO sepa_ro;

-- Create dedicated database for Keycloak identity provider (when using --profile keycloak)
SELECT 'CREATE DATABASE keycloak OWNER sepa_admin'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'keycloak')\gexec
