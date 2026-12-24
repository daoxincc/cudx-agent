CREATE TABLE migration_audit_item (
    id         UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id  VARCHAR(64)  NOT NULL,
    code       VARCHAR(64)  NOT NULL,
    title      VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
