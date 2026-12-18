SELECT copies.track_id, count(*), EXISTS (
    SELECT 1 FROM catalog_copies other
    WHERE other.track_id=copies.track_id AND other.source_id<>?1
) AS has_other_copy
FROM catalog_copies copies
WHERE copies.source_id=?1
GROUP BY copies.track_id
ORDER BY copies.track_id;
