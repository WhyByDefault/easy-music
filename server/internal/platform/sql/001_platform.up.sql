-- 正式平台基座元数据表：迁移记录与后台持久化配置。
-- 仅用于空白数据库初始化，既有数据库须先通过 application_id 与 user_version 校验。
CREATE TABLE schema_migrations (
    version INTEGER PRIMARY KEY CHECK (version > 0),
    module TEXT NOT NULL CHECK (length(trim(module)) > 0),
    name TEXT NOT NULL CHECK (length(trim(name)) > 0),
    applied_at TEXT NOT NULL CHECK (length(trim(applied_at)) > 0)
);

CREATE TABLE platform_settings (
    key TEXT PRIMARY KEY CHECK (length(trim(key)) > 0),
    value TEXT NOT NULL,
    updated_at TEXT NOT NULL CHECK (length(trim(updated_at)) > 0)
);

PRAGMA application_id = 1162691650;
PRAGMA user_version = 1;
