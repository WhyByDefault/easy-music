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
