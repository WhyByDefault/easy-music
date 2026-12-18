-- 身份认证与会话基座表（v2）：不可逆初始化状态、用户、设备会话、轮换防重放记录与脱敏审计日志。
CREATE TABLE system_state (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    initialized INTEGER NOT NULL CHECK (initialized = 1),
    initialized_at TEXT NOT NULL CHECK (length(trim(initialized_at)) > 0),
    initial_admin_user_id TEXT NOT NULL CHECK (length(trim(initial_admin_user_id)) > 0)
);

CREATE TABLE users (
    id TEXT PRIMARY KEY CHECK (length(trim(id)) > 0),
    username TEXT NOT NULL UNIQUE CHECK (length(trim(username)) >= 3),
    display_name TEXT NOT NULL CHECK (length(trim(display_name)) > 0),
    role TEXT NOT NULL CHECK (role IN ('admin', 'member')),
    status TEXT NOT NULL CHECK (status IN ('active', 'disabled')),
    password_hash TEXT NOT NULL CHECK (length(trim(password_hash)) > 0),
    auth_version INTEGER NOT NULL DEFAULT 1 CHECK (auth_version >= 1),
    last_login_at TEXT,
    created_at TEXT NOT NULL CHECK (length(trim(created_at)) > 0),
    updated_at TEXT NOT NULL CHECK (length(trim(updated_at)) > 0)
);

CREATE INDEX idx_users_role_status ON users (role, status);

CREATE TABLE sessions (
    id TEXT PRIMARY KEY CHECK (length(trim(id)) > 0),
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    transport TEXT NOT NULL CHECK (transport IN ('cookie', 'bearer')),
    device_name TEXT NOT NULL DEFAULT '',
    access_token_hash TEXT NOT NULL UNIQUE CHECK (length(access_token_hash) = 64),
    refresh_token_hash TEXT NOT NULL UNIQUE CHECK (length(refresh_token_hash) = 64),
    csrf_token_hash TEXT NOT NULL DEFAULT '',
    auth_version INTEGER NOT NULL CHECK (auth_version >= 1),
    access_expires_at TEXT NOT NULL CHECK (length(trim(access_expires_at)) > 0),
    refresh_expires_at TEXT NOT NULL CHECK (length(trim(refresh_expires_at)) > 0),
    absolute_expires_at TEXT NOT NULL CHECK (length(trim(absolute_expires_at)) > 0),
    last_used_at TEXT NOT NULL CHECK (length(trim(last_used_at)) > 0),
    revoked_at TEXT,
    revoked_reason TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL CHECK (length(trim(created_at)) > 0)
);

CREATE INDEX idx_sessions_user_id ON sessions (user_id);
CREATE INDEX idx_sessions_refresh_expires_at ON sessions (refresh_expires_at);

CREATE TABLE session_rotated_tokens (
    refresh_token_hash TEXT PRIMARY KEY CHECK (length(refresh_token_hash) = 64),
    session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
    rotated_at TEXT NOT NULL CHECK (length(trim(rotated_at)) > 0),
    expires_at TEXT NOT NULL CHECK (length(trim(expires_at)) > 0)
);

CREATE INDEX idx_session_rotated_tokens_session_id ON session_rotated_tokens (session_id);

CREATE TABLE audit_logs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    occurred_at TEXT NOT NULL CHECK (length(trim(occurred_at)) > 0),
    actor_user_id TEXT,
    action TEXT NOT NULL CHECK (length(trim(action)) > 0),
    target_type TEXT NOT NULL DEFAULT '',
    target_id TEXT NOT NULL DEFAULT '',
    outcome TEXT NOT NULL CHECK (outcome IN ('success', 'failure', 'denied')),
    code TEXT NOT NULL DEFAULT '',
    request_id TEXT NOT NULL DEFAULT ''
);

CREATE INDEX idx_audit_logs_occurred_at ON audit_logs (occurred_at DESC);
