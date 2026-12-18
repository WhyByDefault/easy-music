# Deployment Guide & Configuration

[简体中文](README.zh-CN.md) · [Music migration](../docs/guides/migration.md) · [JSON config example](config.example.json) · [Env example](easymusic.env.example)

**No image or prebuilt binary has been published from this repository yet.** This guide covers starting the server from source, configuring the runtime and keeping storage directories separate. See the [roadmap](../docs/product/roadmap.md) for planned releases.

## Prerequisites

| Prepare | Intended use |
| --- | --- |
| A Linux host, amd64 or arm64 (macOS also supported for local development) | One pure Go process (`CGO_ENABLED=0`) serving the API and the embedded admin console |
| A persistent local data directory | SQLite with WAL, settings, uploads, imports and managed metadata. Do not put the database on SMB or NFS |
| Read-only music folders | Existing local or mounted music, including NAS shares, isolated from data and backup directories |
| Separate writable storage | Temporary files, bounded transcoding cache and backup destination |
| FFmpeg and ffprobe | Included in the planned image; bare-metal installs can place them on `PATH` or specify explicit paths |

One CPU core and 1 GB of memory remain an unverified validation target. In P0, 20 simultaneous original WAV streams passed an isolated 5-minute baseline on a 2-core, 2 GB Linux arm64 VM with zero errors, while 1C/1GB, multi-track rotation, combined scan/transcode load, native amd64 hardware, and NAS mounts are still unverified (see [P0-12 review](../docs/development/p0-decision.md)). No production capacity claim is made yet.

## Configuration Precedence & Reference

Settings are resolved in strict descending order: **`EASYMUSIC_*` environment variables > JSON config file (`-config` or `EASYMUSIC_CONFIG`) > persistent DB settings > built-in defaults**.

1. Phase 1 resolves listen address, data root, database path, directory isolation boundaries, and explicit audio tool paths **before creating or opening the database**.
2. Any value supplied via environment variables or the JSON config file is **deployment-locked (read-only)**. Unknown CLI flags, unknown JSON fields, unknown `EASYMUSIC_*` env vars, invalid ports, unwritable directories, or overlapping/nested directories (checked after resolving symlinks) fail safely without creating a database.
3. Sensitive settings, raw filesystem paths, credentials, URLs, and query strings are never echoed to structured diagnostics or HTTP error responses.

| Environment Variable | JSON Key | DB Setting Key | Default | Lock & Validation |
| --- | --- | --- | --- | --- |
| `EASYMUSIC_CONFIG` (or `-config`) | — | — | empty | Optional JSON config file path (`-config` takes precedence over `EASYMUSIC_CONFIG`) |
| `EASYMUSIC_LISTEN_HOST` | `listenHost` | — | `127.0.0.1` | Deployment-locked; valid IP or `localhost` |
| `EASYMUSIC_PORT` | `port` | — | `8080` | Deployment-locked; `0`–`65535` (`0` picks an ephemeral port) |
| `EASYMUSIC_DATA_DIR` | `dataDir` | — | **required** | Deployment-locked; existing writable local directory |
| `EASYMUSIC_DB_PATH` | `dbPath` | — | `<dataDir>/easymusic.db` | Deployment-locked; regular file on a writable local filesystem (symlinks rejected) |
| `EASYMUSIC_ALLOWED_SOURCE_ROOTS` | `allowedSourceRoots` | — | `[]` | Deployment-locked; `:`-separated in env on Unix; must exist and be separate from data/db/backup dirs |
| `EASYMUSIC_BACKUP_DIR` | `backupDir` | — | empty | Deployment-locked; when set, must exist, be writable, and be separate from data/db/source dirs |
| `EASYMUSIC_CACHE_DIR` | `cacheDir` | — | `<dataDir>/cache` | Deployment-locked; custom path must exist, be writable, and be isolated from sources/backup |
| `EASYMUSIC_TEMP_DIR` | `tempDir` | — | `<dataDir>/temp` | Deployment-locked; custom path must exist, be writable, and be isolated from sources/backup/cache |
| `EASYMUSIC_FFMPEG_PATH` | `ffmpegPath` | — | `ffmpeg` | Deployment-locked; verified via `LookPath` on startup when explicitly configured |
| `EASYMUSIC_FFPROBE_PATH` | `ffprobePath` | — | `ffprobe` | Deployment-locked; verified via `LookPath` on startup when explicitly configured |
| `EASYMUSIC_LOG_LEVEL` | `logLevel` | — | `info` | Deployment-locked; `debug`, `info`, `warn`, `error` |
| `EASYMUSIC_SHUTDOWN_TIMEOUT_SECONDS` | `shutdownTimeoutSeconds` | — | `10` | Deployment-locked; graceful shutdown timeout (`1`–`300` seconds) |
| `EASYMUSIC_BOOTSTRAP_TOKEN` | — | — | empty | Deployment-locked, redacted; one-time bootstrap token via env only (≥ 24 chars), never stored in JSON config or logs |
| `EASYMUSIC_BOOTSTRAP_TOKEN_FILE` | `bootstrapTokenFile` | — | empty | Deployment-locked, redacted; owner-only (`0600`) bootstrap token file; when neither is set on an empty DB, `<dataDir>/bootstrap.token` (`0600`) is generated atomically and removed once bootstrap succeeds |
| `EASYMUSIC_COOKIE_SECURE` | `cookieSecure` | — | `auto` | Deployment-locked; `auto` (TLS requests), `always` (recommended behind HTTPS reverse proxies), `never` |
| `EASYMUSIC_TRANSCODE_ENABLED` | `transcodeEnabled` | `transcode.enabled` | `false` | Mutable (locked if set via env/file); boolean |
| `EASYMUSIC_TRANSCODE_MAX_JOBS` | `transcodeMaxJobs` | `transcode.max_jobs` | Dynamic by `GOMAXPROCS` (`1`–`4`) | Mutable (locked if set via env/file); `0`–`8`, effective concurrency is capped by CPU quota |
| `EASYMUSIC_TRANSCODE_CACHE_MAX_BYTES` | `transcodeCacheMaxBytes` | `transcode.cache_max_bytes` | `536870912` (512 MiB) | Mutable (locked if set via env/file); non-negative integer |
| `EASYMUSIC_DEFAULT_QUALITY` | `defaultQuality` | `streaming.default_quality` | `original` | Mutable (locked if set via env/file); `original`, `256`, `128`, `64` |
| `EASYMUSIC_SCAN_MAX_CONCURRENCY` | `scanMaxConcurrency` | `scan.max_concurrency` | `2` | Mutable (locked if set via env/file); `1`–`8` |

## Local Filesystem Detection Boundaries

SQLite WAL requires same-host local file locking. Startup automatically rejects recognized network filesystems:
- **Linux**: automatically detects and rejects `NFS`, `SMB`/`SMB2`, `CIFS`, `NCP`, and `AFS`.
- **macOS**: automatically detects and rejects `nfs`, `smbfs`, `cifs`, `afpfs`, `webdav`, and `ftp`.
- **Unverifiable mounts**: FUSE layers, container volume drivers hiding remote storage, or platforms other than Linux/macOS cannot be reliably auto-detected. Operators must manually verify that `EASYMUSIC_DATA_DIR` and `EASYMUSIC_DB_PATH` reside on local host storage before deploying.

## Build, First-Run Ready, and Restart Commands

Build the pure Go binary and start from an empty isolated directory:

```sh
# 1. Pure Go build (no C compiler or CGO required)
(cd server && CGO_ENABLED=0 go build -trimpath -o bin/easymusic ./cmd/easymusic)

# 2. First start from an empty data directory (Option A: env vars)
DATA_DIR="$(mktemp -d)"
EASYMUSIC_DATA_DIR="$DATA_DIR" EASYMUSIC_PORT=8080 server/bin/easymusic

# Or start with a JSON config file (Option B: copy deploy/config.example.json and edit paths)
# server/bin/easymusic -config /path/to/config.json
```

Once ready, the process prints its bound address (e.g., `127.0.0.1:8080`) on the first line of stdout and emits JSON structured diagnostics to stderr. Verify readiness and capabilities from another terminal:

```sh
curl -i http://127.0.0.1:8080/v1/health
curl -i http://127.0.0.1:8080/v1/info
```

Send `Ctrl+C` (`SIGINT`) or `SIGTERM` for graceful shutdown: the server stops accepting new requests, drains in-flight work within the configured timeout, closes SQLite cleanly, and releases the port. Starting again with the same `DATA_DIR` reopens the existing database without rebuilding it, and refuses to touch P0 experimental databases, unknown databases, or databases from a newer schema version.

## Accounts, Backups, and Recovery

Initial setup requires the deployer's one-time bootstrap token (`EASYMUSIC_BOOTSTRAP_TOKEN`, `EASYMUSIC_BOOTSTRAP_TOKEN_FILE`, or the `0600` `<dataDir>/bootstrap.token` generated automatically on first start against an empty database) via `POST /v1/bootstrap/admin`. Once the initial admin is created, bootstrap is permanently locked and any auto-generated token file is deleted. Thereafter only administrators can create accounts (no self-registration or invite endpoints), passwords are stored with Argon2id, and deployments behind HTTPS reverse proxies should set `EASYMUSIC_COOKIE_SECURE=always`. AudioRelay is optional (all external capabilities are disabled in P1). No external database, vendor login, or analytics service is required by the design. Program updates remain under operator control.

Administrators can create and list accounts at `/v1/admin/members`, then enable or disable accounts, reset passwords, and revoke device sessions by member ID. Members can manage their own devices at `/v1/auth/sessions`. `POST /v1/auth/password` verifies the current password and issues new credentials for the current device with its original absolute expiry. Disabling an account or resetting its password signs it out on all devices. Re-enabling the account requires a new sign-in. See the [member governance API](../docs/specs/p1/s2-identity.md#p1-04-成员治理接口) for endpoints and pagination.

The default backup includes the database, business settings, covers, lyrics, and metadata. A full backup also includes managed uploads and imports. Back up read-only music folders and deployment secrets separately. Before applying schema upgrades, the server atomically publishes and integrity-checks a pre-upgrade snapshot; any real production data migration or live restore requires documenting impact and rollback steps for human review first.

## Scan a read-only music library

Set `EASYMUSIC_ALLOWED_SOURCE_ROOTS` or `allowedSourceRoots`, then register a source through the [administrator catalog API](../api/openapi/README.md#正式曲库扫描). Mount the library read-only and provide FFmpeg and ffprobe with seekable file-descriptor input support. You can configure a small, stable file as a mount probe. The scanner recognizes FLAC, ALAC, MP3, and AAC plus matching `.lrc`, `.png`, `.jpg`, and `.jpeg` files. If a mount goes offline or unexpectedly becomes empty, the catalog keeps its existing copies. Verify the mount and retry.

Schema v3 adds tables for sources, scan tasks, tracks, copies, and covers. Check the snapshot directory and available disk space before upgrading. To roll back, stop the service and restore the pre-upgrade v2 snapshot with the previous binary. Preserve writes made after the upgrade separately. Have the upgrade reviewed before applying it to an existing installation.

## Upload managed audio in batches

Admins can submit audio and review each result through the [batch upload API](../api/openapi/README.md#正式批量上传). The server stores managed audio in `<dataDir>/uploads`. Keep the database, cache, temporary files, backup destination, and read-only music folders outside this directory. When restoring a full backup, restore the managed files with the corresponding database snapshot.

When an upload reports `item_unavailable` for an existing managed copy, restore access to that copy, then resubmit the failed item with its original batch and item IDs.

## Embedded Admin Console & Schema v7 Upgrade

- **Same-origin embedded admin console**: Admin UI assets are embedded directly into the pure Go `easymusic` binary at build time with no separate frontend daemon and no external CDN resources. Open `/admin/` on the same origin (`/admin` returns `307` to `/admin/`) for initial admin setup, sign-in, member governance, audit summaries, and device management. The console uses same-origin `HttpOnly` session cookies (`em_session`, `em_refresh`) plus `em_csrf` / `X-CSRF-Token` CSRF protection; behind an HTTPS reverse proxy, set `EASYMUSIC_COOKIE_SECURE=always` and preserve the original `Host` and scheme.
- **Schema v6→v7 (`007_play_events`) upgrade & rollback**: v7 adds `member_play_events` and `catalog_track_delist_windows` and backfills existing delisting states from `catalog_track_overrides` without altering existing tracks, copies, or accounts (`catalogscan` explicitly maintains delist windows during delist/restore transactions while `playhistory` reads them read-only). An atomic, integrity-checked `0600` v6 pre-upgrade snapshot is published before migrating. To roll back, stop the server, preserve the current v7 database separately, and restore the pre-upgrade v6 snapshot with the previous binary (or run `007_play_events.down.sql` after offline verification). Play events and delist windows recorded after the upgrade will not exist in the v6 snapshot. Review any live database upgrade before applying it.
