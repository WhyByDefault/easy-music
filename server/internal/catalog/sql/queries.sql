-- name: AddTracks :execrows
INSERT OR IGNORE INTO tracks (id, title)
SELECT json_extract(value, '$.id'), json_extract(value, '$.title')
FROM json_each(CAST(sqlc.arg(batch) AS TEXT));

-- name: RenameTrack :execrows
UPDATE tracks SET title = ? WHERE id = ?;

-- name: RemoveTrack :execrows
DELETE FROM tracks WHERE id = ? AND NOT EXISTS (SELECT 1 FROM play_events WHERE track_id = tracks.id);

-- name: ListTracks :many
SELECT id, title FROM tracks ORDER BY id LIMIT ? OFFSET ?;

-- name: LegacyIdentity :one
SELECT identity FROM legacy_source;

-- name: BindSource :exec
INSERT OR REPLACE INTO legacy_source(identity,last_full)
VALUES (?,strftime('%Y-%m-%dT%H:%M:%SZ','now'));

-- name: ClearLocations :exec
DELETE FROM locations;

-- name: MarkUnseen :exec
UPDATE locations SET seen=0 WHERE seen=1 AND path NOT IN
(SELECT json_extract(value,'$.Path') FROM json_each(CAST(sqlc.arg(batch) AS TEXT)));

-- name: AddScannedMedia :exec
INSERT OR IGNORE INTO media(id)
SELECT json_extract(value,'$.Track') FROM json_each(CAST(sqlc.arg(batch) AS TEXT));

-- name: SaveLocations :exec
INSERT INTO locations(path,digest,track,lyrics,title)
SELECT json_extract(value,'$.Path'),json_extract(value,'$.Digest'),json_extract(value,'$.Track'),
       json_extract(value,'$.Lyrics'),json_extract(value,'$.Title')
FROM json_each(CAST(sqlc.arg(batch) AS TEXT)) WHERE true
ON CONFLICT(path) DO UPDATE SET digest=excluded.digest,track=excluded.track,lyrics=excluded.lyrics,seen=1
WHERE digest<>excluded.digest OR lyrics<>excluded.lyrics OR seen=0;

-- name: DelistMedia :execrows
UPDATE media SET manual=1 WHERE id=?;

-- name: StartImport :exec
INSERT INTO import_tasks(member,title,candidate,job) VALUES(?,?,?,?);

-- name: ReplaceJob :exec
UPDATE import_tasks SET job=sqlc.arg(new_job) WHERE job=sqlc.arg(old_job);

-- name: AddMedia :exec
INSERT OR IGNORE INTO media(id) VALUES(?);

-- name: SaveImport :exec
INSERT INTO imported(track,lyrics) VALUES(?,?)
ON CONFLICT(track) DO UPDATE SET lyrics=excluded.lyrics
WHERE imported.lyrics='' AND excluded.lyrics<>'';

-- name: CompleteImport :exec
UPDATE import_tasks SET track=? WHERE job=?;

-- name: RecordReuse :exec
INSERT INTO import_tasks(member,title,candidate,job,track) VALUES(?,?,?,?,?)
ON CONFLICT(member,title,candidate) DO UPDATE SET job=excluded.job,track=excluded.track
WHERE import_tasks.track IS NULL;

-- name: AppendItem :exec
INSERT OR IGNORE INTO playlist_items(member,track,title) VALUES(?,?,?);

-- name: CountImported :one
SELECT count(*) FROM imported WHERE track=?;

-- name: FindImport :one
SELECT member,job,track,coalesce(manual,0) AS manual, member<>CAST(sqlc.arg(requester) AS TEXT) AS other_member
FROM import_tasks LEFT JOIN media ON track=id
WHERE title=sqlc.arg(title) AND candidate=sqlc.arg(candidate) AND job NOT GLOB 'reuse:*'
ORDER BY track IS NULL,other_member,member LIMIT 1;

-- name: MediaState :one
SELECT manual,CAST(coalesce(nullif((SELECT max(lyrics) FROM locations WHERE track=id AND seen=1),''),
       imported.lyrics,'') AS TEXT) AS lyrics
FROM media LEFT JOIN imported ON id=track WHERE id=?;
