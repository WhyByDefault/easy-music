-- 回退身份认证与会话基座表（仅用于隔离回滚演练或经人工深审的回退步骤，会清除账号与会话记录）。
DROP INDEX IF EXISTS idx_audit_logs_occurred_at;
DROP TABLE IF EXISTS audit_logs;
DROP INDEX IF EXISTS idx_session_rotated_tokens_session_id;
DROP TABLE IF EXISTS session_rotated_tokens;
DROP INDEX IF EXISTS idx_sessions_refresh_expires_at;
DROP INDEX IF EXISTS idx_sessions_user_id;
DROP TABLE IF EXISTS sessions;
DROP INDEX IF EXISTS idx_users_role_status;
DROP TABLE IF EXISTS users;
DROP TABLE IF EXISTS system_state;
DELETE FROM schema_migrations WHERE version = 2;
PRAGMA user_version = 1;
