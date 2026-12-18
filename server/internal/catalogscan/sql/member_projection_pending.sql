WITH picked AS (
    SELECT track_id, token FROM member_catalog_pending ORDER BY track_id LIMIT ?
)
SELECT p.track_id, p.token, c.source_id, c.path, c.metadata
FROM picked p
LEFT JOIN catalog_copies c ON c.track_id=p.track_id AND NOT EXISTS (
    SELECT 1 FROM catalog_track_overrides WHERE track_id=p.track_id AND delisted=1
)
ORDER BY p.track_id, c.source_id, c.path;
