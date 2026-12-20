-- 歌单、顺序与封面只由个人资产模块维护。
CREATE TABLE member_playlists (
    id TEXT PRIMARY KEY,
    owner_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title TEXT NOT NULL CHECK(length(title) BETWEEN 1 AND 200),
    description TEXT NOT NULL CHECK(length(description) <= 2000),
    public INTEGER NOT NULL DEFAULT 0 CHECK(public IN (0, 1)),
    version INTEGER NOT NULL DEFAULT 1 CHECK(version >= 1),
    cover_type TEXT NOT NULL DEFAULT '' CHECK(cover_type IN ('', 'image/png', 'image/jpeg')),
    cover_content BLOB,
    CHECK((cover_type = '' AND cover_content IS NULL) OR
          (cover_type <> '' AND length(cover_content) BETWEEN 1 AND 4194304))
) STRICT;
CREATE INDEX member_playlists_owner ON member_playlists(owner_id,id);
CREATE INDEX member_playlists_public ON member_playlists(public,id);

CREATE TABLE member_playlist_tracks (
    playlist_id TEXT NOT NULL REFERENCES member_playlists(id) ON DELETE CASCADE,
    track_id TEXT NOT NULL REFERENCES catalog_tracks(id),
    position INTEGER NOT NULL CHECK(position BETWEEN 0 AND 999),
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    PRIMARY KEY(playlist_id,track_id),
    UNIQUE(playlist_id,position)
) STRICT;
