-- 回退版本 7：移除播放事件表与下架区间表，保留已有曲库与身份表。
DROP TABLE member_play_events;
DROP TABLE catalog_track_delist_windows;
