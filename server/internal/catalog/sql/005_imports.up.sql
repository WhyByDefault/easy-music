CREATE TABLE imported (
    track TEXT PRIMARY KEY REFERENCES media(id),
    lyrics TEXT NOT NULL
);
CREATE TABLE import_tasks (
    member TEXT NOT NULL,
    title TEXT NOT NULL,
    candidate TEXT NOT NULL,
    job TEXT NOT NULL UNIQUE,
    track TEXT REFERENCES imported(track),
    PRIMARY KEY(member,title,candidate)
);
CREATE INDEX imported_titles ON import_tasks(title,track);
CREATE TABLE playlist_items (
    position INTEGER PRIMARY KEY,
    member TEXT NOT NULL,
    track TEXT NOT NULL REFERENCES media(id),
    title TEXT NOT NULL,
    UNIQUE(member,track)
);
CREATE INDEX playlist_order ON playlist_items(member,position);
ALTER TABLE locations ADD COLUMN title TEXT NOT NULL DEFAULT '';
CREATE INDEX local_titles ON locations(title,track);
CREATE VIEW available_titles AS
    SELECT title,track FROM locations
    UNION ALL SELECT title,track FROM import_tasks WHERE track IS NOT NULL;
PRAGMA user_version = 5;
