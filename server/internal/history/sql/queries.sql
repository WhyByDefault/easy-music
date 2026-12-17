-- name: ListEvents :many
SELECT event_id, track_id, played_at FROM play_events
WHERE member=? ORDER BY event_id LIMIT ? OFFSET ?;
