-- 正式库版本 7：成员幂等播放事件与曲目下架历史时间窗。
CREATE TABLE catalog_track_delist_windows (
    seq INTEGER PRIMARY KEY,
    track_id TEXT NOT NULL REFERENCES catalog_tracks(id),
    delisted_at TEXT NOT NULL CHECK (length(trim(delisted_at)) > 0),
    restored_at TEXT CHECK (restored_at IS NULL OR length(trim(restored_at)) > 0)
) STRICT;

CREATE INDEX idx_catalog_track_delist_windows_track
    ON catalog_track_delist_windows (track_id, seq);

CREATE UNIQUE INDEX idx_catalog_track_delist_windows_open
    ON catalog_track_delist_windows (track_id)
    WHERE restored_at IS NULL;

-- 回填升级前已存在的下架状态；若当前处于下架中，不继承上一轮残留的 restored_at。
INSERT INTO catalog_track_delist_windows (track_id, delisted_at, restored_at)
SELECT track_id, delisted_at, CASE WHEN delisted = 0 THEN restored_at ELSE NULL END
FROM catalog_track_overrides
WHERE delisted = 1 OR restored_at IS NOT NULL;

CREATE TRIGGER play_history_delist_window_insert
AFTER INSERT ON catalog_track_overrides
WHEN new.delisted = 1 BEGIN
    INSERT INTO catalog_track_delist_windows (track_id, delisted_at, restored_at)
    VALUES (new.track_id, new.delisted_at, NULL);
END;

CREATE TRIGGER play_history_delist_window_insert_closed
AFTER INSERT ON catalog_track_overrides
WHEN new.delisted = 0 AND new.restored_at IS NOT NULL BEGIN
    INSERT INTO catalog_track_delist_windows (track_id, delisted_at, restored_at)
    VALUES (new.track_id, new.delisted_at, new.restored_at);
END;

CREATE TRIGGER play_history_delist_window_open
AFTER UPDATE OF delisted ON catalog_track_overrides
WHEN old.delisted = 0 AND new.delisted = 1 BEGIN
    INSERT INTO catalog_track_delist_windows (track_id, delisted_at, restored_at)
    VALUES (new.track_id, new.delisted_at, NULL);
END;

CREATE TRIGGER play_history_delist_window_close
AFTER UPDATE OF delisted ON catalog_track_overrides
WHEN old.delisted = 1 AND new.delisted = 0 AND new.restored_at IS NOT NULL BEGIN
    UPDATE catalog_track_delist_windows
    SET restored_at = new.restored_at
    WHERE track_id = new.track_id AND restored_at IS NULL;
END;

CREATE TABLE member_play_events (
    seq INTEGER PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    event_id TEXT NOT NULL CHECK (length(event_id) BETWEEN 1 AND 64),
    track_id TEXT NOT NULL REFERENCES catalog_tracks(id),
    played_at TEXT NOT NULL CHECK (length(trim(played_at)) > 0),
    played_at_sec INTEGER NOT NULL,
    played_at_nsec INTEGER NOT NULL CHECK (played_at_nsec BETWEEN 0 AND 999999999),
    received_at TEXT NOT NULL CHECK (length(trim(received_at)) > 0),
    UNIQUE (user_id, event_id)
) STRICT;

CREATE INDEX idx_member_play_events_user_order
    ON member_play_events (user_id, played_at_sec DESC, played_at_nsec DESC, seq DESC);
