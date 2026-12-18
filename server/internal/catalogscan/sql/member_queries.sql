-- name: LockMemberCatalogRevision :exec
UPDATE member_catalog_revision SET revision=revision WHERE id=1;

-- name: AdvanceMemberCatalogRevision :exec
UPDATE member_catalog_revision SET revision=revision+1;

-- name: InsertMemberTrack :one
INSERT INTO member_catalog_tracks (id, sort_name, disc, track_no, copies, metadata, cover_id, rank_fields, pinyin_fields, title_search)
VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
RETURNING seq;

-- name: InsertMemberGroup :exec
INSERT OR IGNORE INTO member_catalog_groups (id, kind, sort_name, parent_id, metadata)
VALUES (?, ?, ?, ?, ?);

-- name: InsertMemberMembership :exec
INSERT INTO member_catalog_membership (track_id, group_id) VALUES (?, ?);
