-- name: ReadPlayEvent :one
SELECT event_id, track_id, played_at, played_at_sec, played_at_nsec, received_at
FROM member_play_events
WHERE user_id = sqlc.arg(user_id) AND event_id = sqlc.arg(event_id);

-- name: TrackExists :one
SELECT EXISTS(SELECT 1 FROM catalog_tracks WHERE id = sqlc.arg(track_id));

-- name: ListTrackDelistWindows :many
SELECT seq, delisted_at, restored_at
FROM catalog_track_delist_windows
WHERE track_id = sqlc.arg(track_id)
ORDER BY seq ASC;

-- name: InsertPlayEvent :exec
INSERT INTO member_play_events (
    user_id, event_id, track_id, played_at, played_at_sec, played_at_nsec, received_at
) VALUES (
    sqlc.arg(user_id), sqlc.arg(event_id), sqlc.arg(track_id),
    sqlc.arg(played_at), sqlc.arg(played_at_sec), sqlc.arg(played_at_nsec), sqlc.arg(received_at)
);

-- name: CountPlayEventsByUser :one
SELECT count(*)
FROM member_play_events
WHERE user_id = sqlc.arg(user_id);

-- name: ListPlayEventsFirstPage :many
SELECT seq, event_id, track_id, played_at, played_at_sec, played_at_nsec, received_at
FROM member_play_events
WHERE user_id = sqlc.arg(user_id)
ORDER BY played_at_sec DESC, played_at_nsec DESC, seq DESC
LIMIT sqlc.arg(page_size);

-- name: ListPlayEventsAfterCursor :many
SELECT seq, event_id, track_id, played_at, played_at_sec, played_at_nsec, received_at
FROM member_play_events
WHERE user_id = sqlc.arg(user_id)
  AND (
      played_at_sec < sqlc.arg(cursor_sec)
      OR (played_at_sec = sqlc.arg(cursor_sec) AND played_at_nsec < sqlc.arg(cursor_nsec))
      OR (played_at_sec = sqlc.arg(cursor_sec) AND played_at_nsec = sqlc.arg(cursor_nsec) AND seq < sqlc.arg(cursor_seq))
  )
ORDER BY played_at_sec DESC, played_at_nsec DESC, seq DESC
LIMIT sqlc.arg(page_size);
