-- name: AddTracks :execrows
INSERT OR IGNORE INTO tracks (id, title)
SELECT json_extract(value, '$.id'), json_extract(value, '$.title')
FROM json_each(CAST(sqlc.arg(batch) AS TEXT));

-- name: RenameTrack :execrows
UPDATE tracks SET title = ? WHERE id = ?;

-- name: RemoveTrack :execrows
DELETE FROM tracks WHERE id = ?;

-- name: ListTracks :many
SELECT id, title FROM tracks ORDER BY id LIMIT ? OFFSET ?;
