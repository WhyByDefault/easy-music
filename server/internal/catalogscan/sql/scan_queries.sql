-- name: ReadScanSource :one
SELECT id,path,identity,probe,probe_digest FROM catalog_sources WHERE id=?;

-- name: CreateScanSource :exec
INSERT INTO catalog_sources(id,path,identity,probe,probe_digest) VALUES(?,?,?,?,?);

-- name: EnqueueScan :exec
INSERT INTO catalog_scans(id,source_id,mode,state) VALUES(?,?,?,'queued');

-- name: ReadScanJob :one
SELECT id,source_id,mode,state,reason,progress FROM catalog_scans WHERE id=?;

-- name: NextQueuedScan :one
SELECT id FROM catalog_scans WHERE state='queued' ORDER BY seq LIMIT 1;

-- name: ListScanFindings :many
SELECT seq,code,file_key FROM catalog_scan_findings
WHERE scan_id=sqlc.arg(scan_id) AND seq>sqlc.arg(cursor) ORDER BY seq LIMIT sqlc.arg(page_size);

-- name: ClearScanFindings :exec
DELETE FROM catalog_scan_findings WHERE scan_id=?;

-- name: ScanExists :one
SELECT EXISTS(SELECT 1 FROM catalog_scans WHERE id=?);

-- name: ListScanSources :many
SELECT s.id,(SELECT job.id FROM catalog_scans job
 WHERE job.source_id=s.id ORDER BY job.seq DESC LIMIT 1) AS latest_scan_id
FROM catalog_sources s WHERE s.id>sqlc.arg(cursor) ORDER BY s.id LIMIT sqlc.arg(page_size);

-- name: ListSourceIdentities :many
SELECT path,identity FROM catalog_sources;

-- name: CatalogTrackExists :one
SELECT EXISTS(SELECT 1 FROM catalog_tracks WHERE id=?);

-- name: ListTrackCopies :many
SELECT source_id,file_key,metadata FROM catalog_copies
WHERE track_id=sqlc.arg(track_id) AND file_key>sqlc.arg(cursor) ORDER BY file_key LIMIT sqlc.arg(page_size);

-- name: ReadReferencedCover :one
SELECT mime,content FROM catalog_covers WHERE catalog_covers.id=sqlc.arg(cover_id) AND EXISTS(
 SELECT 1 FROM catalog_copies WHERE json_extract(metadata,'$.cover.value')=sqlc.arg(cover_id));

-- name: CatalogSourceBusy :one
SELECT EXISTS(SELECT 1 FROM catalog_scans WHERE source_id=? AND state IN ('queued','running','canceling'));

-- name: UpdateScanState :exec
UPDATE catalog_scans SET state=? WHERE id=?;

-- name: UpdateScanProgress :exec
UPDATE catalog_scans SET progress=? WHERE id=?;

-- name: ReadScanState :one
SELECT state FROM catalog_scans WHERE id=?;

-- name: FinishScan :exec
UPDATE catalog_scans SET state=sqlc.arg(state),reason=nullif(sqlc.arg(finish_reason),''),progress=sqlc.arg(progress)
WHERE id=sqlc.arg(id);

-- name: DeleteScanFiles :exec
DELETE FROM catalog_scan_files WHERE scan_id=?;

-- name: DeleteScanCovers :exec
DELETE FROM catalog_scan_covers WHERE scan_id=?;

-- name: StageCover :exec
INSERT OR IGNORE INTO catalog_scan_covers(scan_id,id,mime,content) VALUES(?,?,?,?);

-- name: StageFinding :exec
INSERT INTO catalog_scan_findings(scan_id,code,file_key) VALUES(?,?,?);

-- name: StageScanFile :exec
INSERT INTO catalog_scan_files(scan_id,path,file_key,digest,track_id,embedded,metadata,parsed)
VALUES(sqlc.arg(scan_id),sqlc.arg(file_path),sqlc.arg(file_key),sqlc.arg(digest),sqlc.arg(track_id),
       sqlc.arg(embedded),json_patch(sqlc.arg(embedded),sqlc.arg(sidecar)),sqlc.arg(parsed))
ON CONFLICT(scan_id,path) DO UPDATE SET digest=excluded.digest,track_id=excluded.track_id,
    embedded=excluded.embedded,metadata=excluded.metadata,parsed=excluded.parsed;

-- name: ScanInputs :many
SELECT path,digest,0 AS pending,0 AS parsed FROM catalog_copies WHERE source_id=sqlc.arg(source_id)
UNION ALL
SELECT path,digest,1 AS pending,parsed FROM catalog_scan_files WHERE scan_id=sqlc.arg(scan_id);

-- name: PublishCovers :exec
INSERT OR IGNORE INTO catalog_covers
SELECT id,mime,content FROM catalog_scan_covers WHERE scan_id=?;

-- name: PublishTracks :exec
INSERT OR IGNORE INTO catalog_tracks
SELECT DISTINCT track_id FROM catalog_scan_files WHERE scan_id=?;

-- name: PublishCopies :exec
INSERT INTO catalog_copies(source_id,path,file_key,digest,track_id,embedded,metadata)
SELECT sqlc.arg(source_id),path,file_key,digest,track_id,embedded,metadata FROM catalog_scan_files
WHERE scan_id=sqlc.arg(scan_id)
ON CONFLICT(source_id,path) DO UPDATE SET file_key=excluded.file_key,digest=excluded.digest,
    track_id=excluded.track_id,embedded=excluded.embedded,metadata=excluded.metadata
WHERE catalog_copies.digest<>excluded.digest OR catalog_copies.track_id<>excluded.track_id
   OR catalog_copies.embedded<>excluded.embedded OR catalog_copies.metadata<>excluded.metadata;

-- name: SettleMissingCopies :exec
DELETE FROM catalog_copies WHERE source_id=sqlc.arg(source_id) AND NOT EXISTS
    (SELECT 1 FROM catalog_scan_files WHERE scan_id=sqlc.arg(scan_id) AND path=catalog_copies.path);
