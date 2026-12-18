-- 回退平台基座元数据表（仅用于隔离演练或经人工深审的回退步骤）。
DROP TABLE IF EXISTS platform_settings;
DROP TABLE IF EXISTS schema_migrations;
PRAGMA user_version = 0;
PRAGMA application_id = 0;
