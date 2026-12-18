-- 曲库读模型可独立重建。副本和手工状态的事务同时登记待投影曲目。
CREATE TABLE member_catalog_revision (
    id INTEGER PRIMARY KEY CHECK (id=1),
    revision INTEGER NOT NULL
) STRICT;
INSERT INTO member_catalog_revision VALUES(1,0);

CREATE TABLE member_catalog_pending (
    track_id TEXT PRIMARY KEY,
    token TEXT NOT NULL DEFAULT (hex(randomblob(16)))
) STRICT;
INSERT INTO member_catalog_pending(track_id) SELECT id FROM catalog_tracks;

CREATE TRIGGER member_copy_insert AFTER INSERT ON catalog_copies BEGIN
    INSERT INTO member_catalog_pending(track_id) VALUES(new.track_id) ON CONFLICT(track_id) DO UPDATE SET token=excluded.token;
END;
CREATE TRIGGER member_copy_update AFTER UPDATE ON catalog_copies BEGIN
    INSERT INTO member_catalog_pending(track_id) VALUES(old.track_id) ON CONFLICT(track_id) DO UPDATE SET token=excluded.token;
    INSERT INTO member_catalog_pending(track_id) VALUES(new.track_id) ON CONFLICT(track_id) DO UPDATE SET token=excluded.token;
END;
CREATE TRIGGER member_copy_delete AFTER DELETE ON catalog_copies BEGIN
    INSERT INTO member_catalog_pending(track_id) VALUES(old.track_id) ON CONFLICT(track_id) DO UPDATE SET token=excluded.token;
END;
CREATE TRIGGER member_override_insert AFTER INSERT ON catalog_track_overrides BEGIN
    INSERT INTO member_catalog_pending(track_id) VALUES(new.track_id) ON CONFLICT(track_id) DO UPDATE SET token=excluded.token;
END;
CREATE TRIGGER member_override_update AFTER UPDATE OF delisted ON catalog_track_overrides
WHEN old.delisted<>new.delisted BEGIN
    INSERT INTO member_catalog_pending(track_id) VALUES(new.track_id) ON CONFLICT(track_id) DO UPDATE SET token=excluded.token;
END;

CREATE TABLE member_catalog_tracks (
    seq INTEGER PRIMARY KEY,
    id TEXT NOT NULL UNIQUE,
    sort_name TEXT NOT NULL,
    disc INTEGER NOT NULL,
    track_no INTEGER NOT NULL,
    copies INTEGER NOT NULL,
    metadata TEXT NOT NULL,
    cover_id TEXT NOT NULL,
    rank_fields TEXT NOT NULL,
    pinyin_fields TEXT NOT NULL,
    title_search TEXT NOT NULL
) STRICT;
CREATE INDEX member_track_name ON member_catalog_tracks(sort_name,id);
CREATE INDEX member_track_album_order ON member_catalog_tracks(disc,track_no,id);
CREATE INDEX member_track_cover ON member_catalog_tracks(cover_id) WHERE cover_id<>'';

CREATE TABLE member_catalog_groups (
    id TEXT PRIMARY KEY,
    kind TEXT NOT NULL,
    sort_name TEXT NOT NULL,
    parent_id TEXT NOT NULL,
    metadata TEXT NOT NULL
) STRICT;
CREATE INDEX member_group_kind ON member_catalog_groups(kind,sort_name,id);
CREATE INDEX member_group_parent ON member_catalog_groups(kind,parent_id,sort_name,id);
CREATE TABLE member_catalog_membership (
    track_id TEXT NOT NULL REFERENCES member_catalog_tracks(id) ON DELETE CASCADE,
    group_id TEXT NOT NULL REFERENCES member_catalog_groups(id),
    PRIMARY KEY(track_id,group_id)
) STRICT;
CREATE INDEX member_group_tracks ON member_catalog_membership(group_id,track_id);
CREATE TRIGGER member_remove_empty_group AFTER DELETE ON member_catalog_membership
WHEN NOT EXISTS(SELECT 1 FROM member_catalog_membership WHERE group_id=old.group_id) BEGIN
    DELETE FROM member_catalog_groups WHERE id=old.group_id;
END;

CREATE VIRTUAL TABLE member_catalog_fts USING fts5(tokens);
