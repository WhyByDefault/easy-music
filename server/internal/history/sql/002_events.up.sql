CREATE TABLE play_events (
    member TEXT NOT NULL,
    event_id INTEGER NOT NULL,
    track_id INTEGER NOT NULL REFERENCES tracks(id),
    played_at TEXT NOT NULL,
    PRIMARY KEY (member, event_id)
) WITHOUT ROWID;
CREATE INDEX events_by_track ON play_events(track_id);
PRAGMA user_version = 2;
