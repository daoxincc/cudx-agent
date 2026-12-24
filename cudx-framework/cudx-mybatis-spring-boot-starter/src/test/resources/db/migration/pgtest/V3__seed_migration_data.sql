INSERT INTO migration_audit_item (tenant_id, code, title, metadata)
VALUES
    ('default', 'MIG-001', '基础权限初始化', '{"source":"flyway","stage":1}'::jsonb),
    ('default', 'MIG-002', '多租户索引初始化', '{"source":"flyway","stage":2}'::jsonb)
ON CONFLICT (tenant_id, code) DO NOTHING;
