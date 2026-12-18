-- 回退版本 7：移除播放事件表、下架区间表及其同步触发器，保留已有曲库与身份表。
DROP TRIGGER play_history_delist_window_close;
DROP TRIGGER play_history_delist_window_open;
DROP TRIGGER play_history_delist_window_insert_closed;
DROP TRIGGER play_history_delist_window_insert;
DROP TABLE member_play_events;
DROP TABLE catalog_track_delist_windows;
