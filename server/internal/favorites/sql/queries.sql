-- name: FavoriteExists :one
SELECT EXISTS(SELECT 1 FROM member_favorites WHERE user_id=? AND track_id=?);

-- name: ReadTrackForFavorite :one
SELECT
    CAST(coalesce(projected.metadata, representative.metadata, '') AS TEXT) AS metadata,
    CAST(CASE
        WHEN override.delisted=1 THEN 'delisted'
        WHEN representative.track_id IS NULL THEN 'missing'
        WHEN EXISTS (
            SELECT 1 FROM catalog_copies copy JOIN catalog_source_availability source ON source.id=copy.source_id
            WHERE copy.track_id=track.id AND source.status='ready'
        ) THEN 'active'
        ELSE 'unavailable'
    END AS TEXT) AS status
FROM catalog_tracks track
LEFT JOIN catalog_track_overrides override ON override.track_id=track.id
LEFT JOIN member_catalog_tracks projected ON projected.id=track.id
LEFT JOIN catalog_copies representative ON representative.file_key=(
    SELECT copy.file_key FROM catalog_copies copy WHERE copy.track_id=track.id ORDER BY copy.file_key LIMIT 1
)
WHERE track.id=?;

-- name: AddFavorite :exec
INSERT INTO member_favorites (user_id,track_id,title,artist) VALUES (?,?,?,?)
ON CONFLICT (user_id,track_id) DO NOTHING;

-- name: RemoveFavorite :exec
DELETE FROM member_favorites WHERE user_id=? AND track_id=?;

-- name: ListFavorites :many
SELECT
    favorite.track_id,
    favorite.title,
    favorite.artist,
    CAST(coalesce(projected.metadata, representative.metadata, '') AS TEXT) AS metadata,
    CAST(CASE
        WHEN override.delisted=1 THEN 'delisted'
        WHEN representative.track_id IS NULL THEN 'missing'
        WHEN EXISTS (
            SELECT 1 FROM catalog_copies copy JOIN catalog_source_availability source ON source.id=copy.source_id
            WHERE copy.track_id=favorite.track_id AND source.status='ready'
        ) THEN 'active'
        ELSE 'unavailable'
    END AS TEXT) AS status
FROM member_favorites favorite
LEFT JOIN catalog_track_overrides override ON override.track_id=favorite.track_id
LEFT JOIN member_catalog_tracks projected ON projected.id=favorite.track_id
LEFT JOIN catalog_copies representative ON representative.file_key=(
    SELECT copy.file_key FROM catalog_copies copy WHERE copy.track_id=favorite.track_id ORDER BY copy.file_key LIMIT 1
)
WHERE favorite.user_id=sqlc.arg(user_id) AND favorite.track_id>sqlc.arg(cursor)
ORDER BY favorite.track_id
LIMIT sqlc.arg(page_size);
