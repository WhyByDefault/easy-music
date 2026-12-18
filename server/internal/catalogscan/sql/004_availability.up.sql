-- 正式库版本 4。缺失由副本关联推导，手工裁决独立于扫描发布。
CREATE TABLE catalog_track_overrides (
    track_id TEXT PRIMARY KEY REFERENCES catalog_tracks(id),
    delisted INTEGER NOT NULL CHECK (delisted IN (0,1)),
    delisted_at TEXT NOT NULL,
    restored_at TEXT
) STRICT;

CREATE VIEW catalog_source_availability AS
SELECT s.id, CASE (
    SELECT coalesce(job.reason,'') FROM catalog_scans job
    WHERE job.source_id=s.id AND (
        job.state='completed' OR
        (job.state='failed' AND job.reason IN ('source_unavailable','scan_incomplete','input_changed','empty_source'))
    )
    ORDER BY job.seq DESC LIMIT 1
)
WHEN 'empty_source' THEN 'suspected_empty'
WHEN 'source_unavailable' THEN 'degraded'
WHEN 'scan_incomplete' THEN 'degraded'
WHEN 'input_changed' THEN 'degraded'
ELSE 'ready' END AS status
FROM catalog_sources s;
