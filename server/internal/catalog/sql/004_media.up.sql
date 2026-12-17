CREATE TABLE legacy_source (identity TEXT PRIMARY KEY, last_full TEXT NOT NULL);
CREATE TABLE media (
    id TEXT PRIMARY KEY,
    manual INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE locations (
    path TEXT PRIMARY KEY,
    digest TEXT NOT NULL,
    track TEXT NOT NULL REFERENCES media(id),
    lyrics TEXT NOT NULL,
    seen INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX locations_track ON locations(track, path);
PRAGMA user_version = 4;
