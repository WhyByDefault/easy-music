-- 正式库版本 3。P0 实验库不会装载此脚本。
CREATE TABLE catalog_sources (
    id TEXT PRIMARY KEY,
    path TEXT NOT NULL UNIQUE,
    identity TEXT NOT NULL UNIQUE,
    probe TEXT NOT NULL,
    probe_digest TEXT NOT NULL
) STRICT;

CREATE TABLE catalog_scans (
    seq INTEGER PRIMARY KEY,
    id TEXT NOT NULL UNIQUE,
    source_id TEXT NOT NULL REFERENCES catalog_sources(id),
    mode TEXT NOT NULL CHECK (mode IN ('full', 'incremental')),
    state TEXT NOT NULL CHECK (state IN ('queued', 'running', 'canceling', 'canceled', 'failed', 'completed')),
    reason TEXT,
    progress TEXT NOT NULL DEFAULT '{}'
) STRICT;
CREATE UNIQUE INDEX catalog_scan_active ON catalog_scans(source_id)
    WHERE state IN ('queued', 'running', 'canceling');
CREATE INDEX catalog_scan_queue ON catalog_scans(seq) WHERE state='queued';
CREATE INDEX catalog_scan_source_history ON catalog_scans(source_id, seq DESC);

CREATE TABLE catalog_tracks (
    id TEXT PRIMARY KEY
) STRICT;

CREATE TABLE catalog_covers (
    id TEXT PRIMARY KEY,
    mime TEXT NOT NULL,
    content BLOB NOT NULL
) STRICT;

CREATE TABLE catalog_copies (
    source_id TEXT NOT NULL REFERENCES catalog_sources(id),
    path TEXT NOT NULL,
    file_key TEXT NOT NULL UNIQUE,
    digest TEXT NOT NULL,
    track_id TEXT NOT NULL REFERENCES catalog_tracks(id),
    embedded TEXT NOT NULL,
    metadata TEXT NOT NULL,
    PRIMARY KEY (source_id, path)
) STRICT;
CREATE INDEX catalog_copy_track ON catalog_copies(track_id, file_key);
CREATE INDEX catalog_copy_cover ON catalog_copies(json_extract(metadata,'$.cover.value'));

-- 候选和检查点可恢复读回。尚未提交的副本不会出现在曲库接口。
CREATE TABLE catalog_scan_files (
    scan_id TEXT NOT NULL REFERENCES catalog_scans(id),
    path TEXT NOT NULL,
    file_key TEXT NOT NULL,
    digest TEXT NOT NULL,
    track_id TEXT NOT NULL,
    embedded TEXT NOT NULL,
    metadata TEXT NOT NULL,
    parsed INTEGER NOT NULL CHECK (parsed IN (0,1)),
    PRIMARY KEY (scan_id, path)
) STRICT;
CREATE INDEX catalog_scan_track ON catalog_scan_files(scan_id, track_id);

CREATE TABLE catalog_scan_covers (
    scan_id TEXT NOT NULL REFERENCES catalog_scans(id),
    id TEXT NOT NULL,
    mime TEXT NOT NULL,
    content BLOB NOT NULL,
    PRIMARY KEY (scan_id, id)
) STRICT;

CREATE TABLE catalog_scan_findings (
    seq INTEGER PRIMARY KEY,
    scan_id TEXT NOT NULL REFERENCES catalog_scans(id),
    code TEXT NOT NULL,
    file_key TEXT NOT NULL
) STRICT;
CREATE INDEX catalog_finding_scan ON catalog_scan_findings(scan_id, seq);
