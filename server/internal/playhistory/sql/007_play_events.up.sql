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
-- 升级后由 catalogscan 在 delist/restore 写事务内显式维护下架窗口，playhistory 仅只读查询。
INSERT INTO catalog_track_delist_windows (track_id, delisted_at, restored_at)
SELECT track_id, delisted_at, CASE WHEN delisted = 0 THEN restored_at ELSE NULL END
FROM catalog_track_overrides
WHERE delisted = 1 OR restored_at IS NOT NULL;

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
