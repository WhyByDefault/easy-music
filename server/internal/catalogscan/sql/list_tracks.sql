WITH picked AS (
    SELECT t.id FROM catalog_tracks t
    WHERE t.id>? AND EXISTS(SELECT 1 FROM catalog_copies c WHERE c.track_id=t.id)
    ORDER BY t.id LIMIT ?
), fields AS (
    SELECT c.track_id,j.key,j.value,row_number() OVER(PARTITION BY c.track_id,j.key
        ORDER BY CASE json_extract(j.value,'$.source') WHEN 'sidecar' THEN 0 WHEN 'embedded' THEN 1 ELSE 2 END,
        c.source_id,c.path) AS priority
    FROM picked p JOIN catalog_copies c ON c.track_id=p.id, json_each(c.metadata) j
), selected_metadata AS (
    SELECT track_id,json_group_object(key,json(value)) AS fields FROM fields WHERE priority=1 GROUP BY track_id
)
SELECT p.id,(SELECT count(*) FROM catalog_copies c WHERE c.track_id=p.id) AS copies,
 CAST(m.fields AS TEXT) AS metadata
FROM picked p JOIN selected_metadata m ON m.track_id=p.id ORDER BY p.id;
