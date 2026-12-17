CREATE TABLE media (
    id TEXT PRIMARY KEY,
    manual INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE locations (
    path TEXT PRIMARY KEY,
    digest TEXT NOT NULL,
    track TEXT NOT NULL REFERENCES media(id),
    lyrics TEXT NOT NULL
);
CREATE INDEX locations_track ON locations(track, path);
PRAGMA user_version = 4;
