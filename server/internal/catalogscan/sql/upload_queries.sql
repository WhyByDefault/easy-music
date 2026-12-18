-- name: ListUploadBatch :many
SELECT * FROM catalog_upload_items WHERE batch_id=? ORDER BY position;

-- name: ListPendingUploads :many
SELECT * FROM catalog_upload_items WHERE status='pending' ORDER BY batch_id, position LIMIT 32;

-- name: InsertUploadItem :exec
INSERT INTO catalog_upload_items(batch_id,item_id,position,object_key) VALUES(?,?,?,?);

-- name: PrepareUploadItem :exec
UPDATE catalog_upload_items SET status='pending',code='',extension=?
WHERE object_key=? AND status IN ('pending','failed');

-- name: FailUploadItem :exec
UPDATE catalog_upload_items SET status='failed',code=sqlc.arg(code),extension=''
WHERE object_key=sqlc.arg(object_key) AND status='pending';

-- name: CommitUploadItem :execrows
UPDATE catalog_upload_items SET status=sqlc.arg(result),track_id=sqlc.arg(track_id)
WHERE object_key=sqlc.arg(object_key) AND status='pending';

-- name: ReadManagedTrackCopy :one
SELECT path,digest FROM catalog_copies WHERE source_id='managed-uploads' AND track_id=?;

-- name: AddUploadTrack :execrows
INSERT INTO catalog_tracks(id) VALUES(?) ON CONFLICT (id) DO NOTHING;

-- name: AddUploadCover :exec
INSERT INTO catalog_covers(id,mime,content) VALUES(?,?,?) ON CONFLICT (id) DO NOTHING;

-- name: AddUploadCopy :exec
INSERT INTO catalog_copies(source_id,path,file_key,digest,track_id,embedded,metadata)
VALUES('managed-uploads',?,?,?,?,sqlc.arg(metadata),sqlc.arg(metadata));
