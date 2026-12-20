-- 订阅只记录成员与原歌单的关系。撤回公开和删除原歌单会移除关系。
CREATE TABLE member_playlist_subscriptions (
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    playlist_id TEXT NOT NULL REFERENCES member_playlists(id) ON DELETE CASCADE,
    PRIMARY KEY(user_id,playlist_id)
) STRICT;
CREATE INDEX member_playlist_subscriptions_playlist ON member_playlist_subscriptions(playlist_id,user_id);
