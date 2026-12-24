ALTER TABLE migration_audit_item
    ADD COLUMN metadata JSONB NOT NULL DEFAULT '{}'::jsonb;

CREATE UNIQUE INDEX uk_migration_audit_item_tenant_code
    ON migration_audit_item (tenant_id, code);
