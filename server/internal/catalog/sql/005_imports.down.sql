DROP VIEW available_titles;
DROP INDEX local_titles;
ALTER TABLE locations DROP COLUMN title;
DROP TABLE playlist_items;
DROP TABLE import_tasks;
DROP TABLE imported;
PRAGMA user_version = 4;
