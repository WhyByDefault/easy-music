WITH wanted AS (SELECT value FROM json_each(?))
SELECT path,digest,track_id,embedded FROM wanted JOIN catalog_copies ON path=value WHERE source_id=?
UNION ALL
SELECT path,digest,track_id,embedded FROM wanted JOIN catalog_scan_files ON path=value WHERE scan_id=?;
