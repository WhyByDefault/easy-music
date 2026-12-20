-- v8 增加本人收藏，保留入收藏时的名称以便辨认已下架或缺失的曲目。
CREATE TABLE member_favorites (
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    track_id TEXT NOT NULL REFERENCES catalog_tracks(id),
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    PRIMARY KEY (user_id, track_id)
) STRICT;
