-- 仅限本实验新建的空库回退。
DROP TRIGGER track_changed;
DROP TRIGGER track_removed;
DROP TRIGGER track_added;
DROP TABLE track_terms;
DROP TABLE tracks;
PRAGMA user_version = 0;
PRAGMA application_id = 0;
