-- 按部署脚本创建测试字典表，数据由测试事务回滚或按随机租户清理。
CREATE TABLE IF NOT EXISTS system_admin.sys_dict_type (
    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
    dict_code       VARCHAR(100) NOT NULL,
    dict_name       VARCHAR(128) NOT NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',   -- ACTIVE / DISABLED
    system_built_in BOOLEAN      NOT NULL DEFAULT FALSE,
    remark          VARCHAR(500) NOT NULL DEFAULT '',
    created_by      VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_by      VARCHAR(64)  NOT NULL DEFAULT 'system',
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    deleted         BOOLEAN      NOT NULL DEFAULT FALSE
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_dict_type_code
    ON system_admin.sys_dict_type (tenant_id, dict_code)
    WHERE deleted = FALSE;

CREATE TABLE IF NOT EXISTS system_admin.sys_dict_item (
    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
    dict_code   VARCHAR(100) NOT NULL,
    item_label  VARCHAR(128) NOT NULL,
    item_value  VARCHAR(128) NOT NULL,
    tag_type    VARCHAR(20)  NOT NULL DEFAULT '',             -- primary / success / warning / danger / info / ''
    css_class   VARCHAR(64)  NOT NULL DEFAULT '',
    is_default  BOOLEAN      NOT NULL DEFAULT FALSE,
    sort_order  INTEGER      NOT NULL DEFAULT 0,
    status      VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',       -- ACTIVE / DISABLED
    remark      VARCHAR(500) NOT NULL DEFAULT '',
    created_by  VARCHAR(64)  NOT NULL DEFAULT 'system',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_by  VARCHAR(64)  NOT NULL DEFAULT 'system',
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    deleted     BOOLEAN      NOT NULL DEFAULT FALSE
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_dict_item_val
    ON system_admin.sys_dict_item (tenant_id, dict_code, item_value)
    WHERE deleted = FALSE;

CREATE INDEX IF NOT EXISTS idx_sys_dict_item_code
    ON system_admin.sys_dict_item (tenant_id, dict_code, sort_order)
    WHERE deleted = FALSE;

ALTER TABLE system_admin.sys_dict_item
    ADD COLUMN IF NOT EXISTS i18n_labels JSONB NOT NULL DEFAULT '{}'::jsonb;
