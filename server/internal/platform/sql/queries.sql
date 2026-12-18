-- name: ListMigrations :many
SELECT version, module, name, applied_at
FROM schema_migrations
ORDER BY version ASC;

-- name: RecordMigration :exec
INSERT INTO schema_migrations (version, module, name, applied_at)
VALUES (?, ?, ?, ?);

-- name: ListSettings :many
SELECT key, value, updated_at
FROM platform_settings
ORDER BY key ASC;

-- name: GetSetting :one
SELECT key, value, updated_at
FROM platform_settings
WHERE key = ?;

-- name: UpsertSetting :exec
INSERT INTO platform_settings (key, value, updated_at)
VALUES (?, ?, ?)
ON CONFLICT(key) DO UPDATE SET
    value = excluded.value,
    updated_at = excluded.updated_at;

-- name: DeleteSetting :exec
DELETE FROM platform_settings
WHERE key = ?;
