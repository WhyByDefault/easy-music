-- 正式库版本 5。批次保留顺序，成功回执与曲库副本在同一事务写入。
CREATE TABLE catalog_upload_items (
    batch_id TEXT NOT NULL,
    item_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    object_key TEXT NOT NULL UNIQUE,
    extension TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','created','duplicate','failed')),
    code TEXT NOT NULL DEFAULT '',
    track_id TEXT REFERENCES catalog_tracks(id),
    PRIMARY KEY (batch_id, item_id),
    UNIQUE (batch_id, position),
    CHECK ((track_id IS NOT NULL) = (status IN ('created','duplicate'))),
    CHECK ((code <> '') = (status = 'failed'))
) STRICT;
CREATE INDEX catalog_upload_pending ON catalog_upload_items(batch_id, position) WHERE status='pending';
CREATE UNIQUE INDEX catalog_managed_upload_track ON catalog_copies(track_id) WHERE source_id='managed-uploads';
