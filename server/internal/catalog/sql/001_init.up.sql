-- 仅用于空白实验库。既有数据库只能按版本校验后打开。
CREATE TABLE tracks (
    id INTEGER PRIMARY KEY CHECK (id > 0),
    title TEXT NOT NULL CHECK (length(trim(title)) BETWEEN 1 AND 200)
);
CREATE VIRTUAL TABLE track_terms USING fts5(title, content='tracks', content_rowid='id');
CREATE TRIGGER track_added AFTER INSERT ON tracks BEGIN
    INSERT INTO track_terms(rowid, title) VALUES (new.id, new.title);
END;
CREATE TRIGGER track_removed AFTER DELETE ON tracks BEGIN
    INSERT INTO track_terms(track_terms, rowid, title) VALUES ('delete', old.id, old.title);
END;
CREATE TRIGGER track_changed AFTER UPDATE OF title ON tracks BEGIN
    INSERT INTO track_terms(track_terms, rowid, title) VALUES ('delete', old.id, old.title);
    INSERT INTO track_terms(rowid, title) VALUES (new.id, new.title);
END;
PRAGMA user_version = 1;
PRAGMA application_id = 1162694704;
