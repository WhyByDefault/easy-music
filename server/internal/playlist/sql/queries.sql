-- name: ReadVisiblePlaylist :one
SELECT p.id,p.owner_id,p.title,p.description,p.public,p.version,p.cover_type,
    CAST(EXISTS(SELECT 1 FROM member_playlist_subscriptions s
        WHERE s.user_id=sqlc.arg(user_id) AND s.playlist_id=p.id) AS INTEGER) AS subscribed
FROM member_playlists p
WHERE p.id=sqlc.arg(playlist_id) AND (p.owner_id=sqlc.arg(user_id) OR p.public=1);

-- name: ReadVersionedPlaylist :one
SELECT version FROM member_playlists WHERE id=sqlc.arg(playlist_id) AND owner_id=sqlc.arg(user_id);

-- name: ListVisiblePlaylists :many
SELECT p.id,p.owner_id,p.title,p.description,p.public,p.version,p.cover_type,
    CAST(EXISTS(SELECT 1 FROM member_playlist_subscriptions s
        WHERE s.user_id=sqlc.arg(user_id) AND s.playlist_id=p.id) AS INTEGER) AS subscribed
FROM member_playlists p
WHERE p.id>sqlc.arg(cursor) AND (
    (CAST(sqlc.arg(only_public) AS INTEGER)=1 AND p.public=1) OR
    (CAST(sqlc.arg(only_public) AS INTEGER)=0 AND (p.owner_id=sqlc.arg(user_id) OR
        (p.public=1 AND EXISTS(SELECT 1 FROM member_playlist_subscriptions s
            WHERE s.user_id=sqlc.arg(user_id) AND s.playlist_id=p.id))))
)
ORDER BY p.id LIMIT sqlc.arg(page_size);

-- name: InsertPlaylist :exec
INSERT INTO member_playlists(id,owner_id,title,description)
VALUES(sqlc.arg(playlist_id),sqlc.arg(user_id),sqlc.arg(title),sqlc.arg(description));

-- name: UpdatePlaylist :exec
UPDATE member_playlists
SET title=sqlc.arg(title),description=sqlc.arg(description),public=sqlc.arg(public),version=version+1
WHERE id=sqlc.arg(playlist_id) AND owner_id=sqlc.arg(user_id);

-- name: DeletePlaylist :exec
DELETE FROM member_playlists WHERE id=sqlc.arg(playlist_id) AND owner_id=sqlc.arg(user_id);

-- name: ReadPlaylistTracks :many
SELECT e.track_id,e.title,e.artist,
    CAST(coalesce(json_extract(t.metadata,'$.title.value'),e.title) AS TEXT) AS display_title,
    CAST(coalesce(json_extract(t.metadata,'$.artists.value'),'') AS TEXT) AS display_artists,
    CAST(CASE
        WHEN o.delisted=1 THEN 'delisted'
        WHEN NOT EXISTS(SELECT 1 FROM catalog_copies c WHERE c.track_id=e.track_id) THEN 'missing'
        WHEN EXISTS(SELECT 1 FROM catalog_copies c JOIN catalog_source_availability s ON s.id=c.source_id
                    WHERE c.track_id=e.track_id AND s.status='ready') THEN 'active'
        ELSE 'unavailable'
    END AS TEXT) AS status
FROM member_playlist_tracks e
LEFT JOIN catalog_track_overrides o ON o.track_id=e.track_id
LEFT JOIN member_catalog_tracks t ON t.id=e.track_id
WHERE e.playlist_id=sqlc.arg(playlist_id)
ORDER BY e.position;

-- name: DeletePlaylistTracks :exec
DELETE FROM member_playlist_tracks WHERE playlist_id=sqlc.arg(playlist_id);

-- name: ReadPlaylistCover :one
SELECT cover_type,cover_content FROM member_playlists
WHERE id=sqlc.arg(playlist_id) AND (owner_id=sqlc.arg(user_id) OR public=1) AND cover_content IS NOT NULL;

-- name: SetPlaylistCover :exec
UPDATE member_playlists SET cover_type=sqlc.arg(cover_type),cover_content=sqlc.narg(cover_content),version=version+1
WHERE id=sqlc.arg(playlist_id) AND owner_id=sqlc.arg(user_id);

-- name: RemovePlaylistSubscriptions :exec
DELETE FROM member_playlist_subscriptions WHERE playlist_id=sqlc.arg(playlist_id);

-- name: InsertPlaylistSubscription :exec
INSERT INTO member_playlist_subscriptions(user_id,playlist_id)
VALUES(sqlc.arg(user_id),sqlc.arg(playlist_id))
ON CONFLICT(user_id,playlist_id) DO NOTHING;

-- name: DeletePlaylistSubscription :exec
DELETE FROM member_playlist_subscriptions WHERE user_id=sqlc.arg(user_id) AND playlist_id=sqlc.arg(playlist_id);

-- name: CopyPublicPlaylist :execrows
INSERT INTO member_playlists(id,owner_id,title,description,cover_type,cover_content)
SELECT sqlc.arg(new_playlist_id),sqlc.arg(user_id),title,description,cover_type,cover_content
FROM member_playlists p WHERE p.id=sqlc.arg(source_playlist_id) AND p.public=1;

-- name: CopyPlaylistTracks :exec
INSERT INTO member_playlist_tracks(playlist_id,track_id,position,title,artist)
SELECT sqlc.arg(new_playlist_id),track_id,position,title,artist FROM member_playlist_tracks e
WHERE e.playlist_id=sqlc.arg(source_playlist_id);
