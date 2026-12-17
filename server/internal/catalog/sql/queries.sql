-- name: AddTracks :execrows
INSERT OR IGNORE INTO tracks (id, title)
SELECT json_extract(value, '$.id'), json_extract(value, '$.title')
FROM json_each(CAST(sqlc.arg(batch) AS TEXT));

-- name: RenameTrack :execrows
UPDATE tracks SET title = ? WHERE id = ?;

-- name: RemoveTrack :execrows
DELETE FROM tracks WHERE id = ? AND NOT EXISTS (SELECT 1 FROM play_events WHERE track_id = tracks.id);

-- name: ListTracks :many
SELECT id, title FROM tracks ORDER BY id LIMIT ? OFFSET ?;
