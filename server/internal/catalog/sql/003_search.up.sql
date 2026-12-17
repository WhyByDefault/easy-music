-- 合成投影独立于驱动对比的曲目表，rowid 为测试者给定的稳定 ID。
CREATE VIRTUAL TABLE search_docs USING fts5(
    tokens, title UNINDEXED, kind UNINDEXED, audience UNINDEXED, folded UNINDEXED
);
PRAGMA user_version = 3;
