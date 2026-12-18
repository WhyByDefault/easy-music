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
WHERE id = ? AND refresh_token_hash = @expected_refresh_token_hash AND revoked_at IS NULL;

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

-- name: RevokeExcessActiveSessionsForUser :exec
UPDATE sessions
SET revoked_at = ?, revoked_reason = 'session_limit_exceeded'
WHERE id IN (
    SELECT s2.id
    FROM sessions s2
    WHERE s2.user_id = ? AND s2.revoked_at IS NULL AND s2.refresh_expires_at > ? AND s2.absolute_expires_at > ?
    ORDER BY s2.last_used_at DESC, s2.created_at DESC
    LIMIT -1 OFFSET ?
);

-- name: DeleteExpiredRotatedTokens :exec
DELETE FROM session_rotated_tokens
WHERE expires_at <= ?;

-- name: InsertAuditLog :exec
INSERT INTO audit_logs (
    occurred_at, actor_user_id, action, target_type, target_id, outcome, code, request_id
) VALUES (?, ?, ?, ?, ?, ?, ?, ?);

-- name: CreateMember :execrows
INSERT INTO users (id, username, display_name, role, status, password_hash, created_at, updated_at)
VALUES (?, ?, ?, ?, 'active', ?, ?, ?)
ON CONFLICT(username) DO NOTHING;

-- name: ListMembers :many
SELECT id, username, display_name, role, status, last_login_at
FROM users
WHERE id > @after_id
ORDER BY id
LIMIT @page_size;

-- name: HasCurrentAccess :one
SELECT EXISTS (
    SELECT 1 FROM sessions s
    JOIN users u ON u.id = s.user_id
    WHERE s.id = @session_id AND s.user_id = @user_id
      AND s.access_token_hash = @access_hash AND s.revoked_at IS NULL
      AND s.access_expires_at > @now AND s.absolute_expires_at > @now
      AND u.status = 'active' AND s.auth_version = u.auth_version
      AND u.role = @expected_role
);

-- name: SetMemberStatus :exec
UPDATE users
SET status = @new_status, updated_at = @now,
    auth_version = auth_version + CASE WHEN @new_status = 'disabled' THEN 1 ELSE 0 END
WHERE id = @user_id;

-- name: UpdateMemberPassword :exec
UPDATE users
SET password_hash = ?, updated_at = ?, auth_version = auth_version + 1
WHERE id = ?;

-- name: RevokeMemberSessions :exec
UPDATE sessions
SET revoked_at = ?, revoked_reason = ?
WHERE user_id = ? AND id <> @keep_session_id AND revoked_at IS NULL;

-- name: ReplaceSessionAfterPasswordChange :exec
UPDATE sessions
SET access_token_hash = ?, refresh_token_hash = ?, csrf_token_hash = ?, auth_version = ?,
    access_expires_at = ?, refresh_expires_at = ?, last_used_at = ?
WHERE id = ?;

-- name: DeleteRotatedTokensForSession :exec
DELETE FROM session_rotated_tokens WHERE session_id = ?;

-- name: MemberExists :one
SELECT EXISTS (SELECT 1 FROM users WHERE id = ?);

-- name: MemberOwnsSession :one
SELECT EXISTS (SELECT 1 FROM sessions WHERE id = ? AND user_id = ?);

-- name: ListMemberSessions :many
SELECT s.id, s.transport, s.device_name, s.access_expires_at, s.refresh_expires_at, s.absolute_expires_at
FROM sessions s
JOIN users u ON u.id = s.user_id
WHERE s.user_id = @user_id AND s.id > @after_id AND s.revoked_at IS NULL
  AND s.refresh_expires_at > @now AND s.absolute_expires_at > @now
  AND u.status = 'active' AND s.auth_version = u.auth_version
ORDER BY s.id
LIMIT @page_size;

-- name: ListGovernanceAudit :many
SELECT id, occurred_at, action, outcome, code, request_id
FROM audit_logs
WHERE (CAST(@before_id AS INTEGER) = 0 OR id < @before_id) AND action IN (
    'member.create', 'member.enable', 'member.disable', 'member.reset_password', 'member.revoke_session'
)
ORDER BY id DESC
LIMIT @page_size;
