-- name: GetSystemState :one
SELECT id, initialized, initialized_at, initial_admin_user_id
FROM system_state
WHERE id = 1;

-- name: InsertSystemState :exec
INSERT INTO system_state (id, initialized, initialized_at, initial_admin_user_id)
VALUES (1, 1, ?, ?);

-- name: CreateUser :exec
INSERT INTO users (
    id, username, display_name, role, status, password_hash, auth_version, last_login_at, created_at, updated_at
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?);

-- name: GetUserByID :one
SELECT id, username, display_name, role, status, password_hash, auth_version, last_login_at, created_at, updated_at
FROM users
WHERE id = ?;

-- name: GetUserByUsername :one
SELECT id, username, display_name, role, status, password_hash, auth_version, last_login_at, created_at, updated_at
FROM users
WHERE username = ?;

-- name: UpdateUserLastLogin :exec
UPDATE users
SET last_login_at = ?, updated_at = ?
WHERE id = ?;

-- name: CountActiveUsersAndAdmins :one
SELECT
    CAST(COUNT(CASE WHEN status = 'active' THEN 1 END) AS INTEGER) AS active_users,
    CAST(COUNT(CASE WHEN status = 'active' AND role = 'admin' THEN 1 END) AS INTEGER) AS active_admins
FROM users;

-- name: CreateSession :exec
INSERT INTO sessions (
    id, user_id, transport, device_name, access_token_hash, refresh_token_hash,
    csrf_token_hash, auth_version, access_expires_at, refresh_expires_at,
    absolute_expires_at, last_used_at, revoked_at, revoked_reason, created_at
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, '', ?);

-- name: GetSessionByAccessTokenHash :one
SELECT
    s.id, s.user_id, s.transport, s.device_name, s.access_token_hash, s.refresh_token_hash,
    s.csrf_token_hash, s.auth_version, s.access_expires_at, s.refresh_expires_at,
    s.absolute_expires_at, s.last_used_at, s.revoked_at, s.revoked_reason, s.created_at,
    u.username, u.display_name, u.role, u.status, u.auth_version AS user_auth_version, u.last_login_at
FROM sessions s
JOIN users u ON u.id = s.user_id
WHERE s.access_token_hash = ?;

-- name: GetSessionByRefreshTokenHash :one
SELECT
    s.id, s.user_id, s.transport, s.device_name, s.access_token_hash, s.refresh_token_hash,
    s.csrf_token_hash, s.auth_version, s.access_expires_at, s.refresh_expires_at,
    s.absolute_expires_at, s.last_used_at, s.revoked_at, s.revoked_reason, s.created_at,
    u.username, u.display_name, u.role, u.status, u.auth_version AS user_auth_version, u.last_login_at
FROM sessions s
JOIN users u ON u.id = s.user_id
WHERE s.refresh_token_hash = ?;

-- name: RotateSessionTokens :execrows
UPDATE sessions
SET
    access_token_hash = ?,
    refresh_token_hash = ?,
    csrf_token_hash = ?,
    access_expires_at = ?,
    refresh_expires_at = ?,
    last_used_at = ?
WHERE id = ? AND refresh_token_hash = ? AND revoked_at IS NULL;

-- name: InsertRotatedToken :exec
INSERT OR IGNORE INTO session_rotated_tokens (refresh_token_hash, session_id, rotated_at, expires_at)
VALUES (?, ?, ?, ?);

-- name: GetRotatedTokenSession :one
SELECT refresh_token_hash, session_id, rotated_at, expires_at
FROM session_rotated_tokens
WHERE refresh_token_hash = ?;

-- name: RevokeSessionByID :execrows
UPDATE sessions
SET revoked_at = ?, revoked_reason = ?
WHERE id = ? AND revoked_at IS NULL;

-- name: CountActiveSessionsByUser :one
SELECT COUNT(*)
FROM sessions
WHERE user_id = ? AND revoked_at IS NULL AND refresh_expires_at > ? AND absolute_expires_at > ?;

-- name: RevokeOldestActiveSessionForUser :exec
UPDATE sessions
SET revoked_at = ?, revoked_reason = 'session_limit_exceeded'
WHERE id = (
    SELECT s2.id
    FROM sessions s2
    WHERE s2.user_id = ? AND s2.revoked_at IS NULL AND s2.refresh_expires_at > ? AND s2.absolute_expires_at > ?
    ORDER BY s2.last_used_at ASC, s2.created_at ASC
    LIMIT 1
);

-- name: DeleteExpiredRotatedTokens :exec
DELETE FROM session_rotated_tokens
WHERE expires_at <= ?;

-- name: InsertAuditLog :exec
INSERT INTO audit_logs (
    occurred_at, actor_user_id, action, target_type, target_id, outcome, code, request_id
) VALUES (?, ?, ?, ?, ?, ?, ?, ?);
