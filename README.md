# EasyMusic

**English** · [简体中文](README.zh-CN.md) · [Roadmap](docs/product/roadmap.md) · [Contributing](CONTRIBUTING.md)

EasyMusic is a self-hosted music project for households and small groups. Point a server at your music, share one catalog, and let each listener keep their own favorites, playlists and listening history.

> **EasyMusic is in development. There is no stable release yet.** See the [roadmap](docs/product/roadmap.md) for the current phase and goals, and [GitHub Issues](https://github.com/yongchangsong/easy-music/issues) for task status.

## What we are building

- **One small server.** Go, SQLite and an embedded web administration console. The container will include FFmpeg and ffprobe. A music folder can stay on a NAS.
- **Native playback.** Android first, with background playback, synchronized lyrics, offline downloads and account switching. iOS, macOS and Windows are planned later.
- **Local ownership.** Administrators create accounts. Core playback works on a local network without a vendor account. Telemetry is off by default.
- **Optional imports.** Text playlists use the local catalog. An independently configured AudioRelay service can supply external search, playlist parsing and imports.

## Where to start

| Goal | Read |
| --- | --- |
| Understand the product | [Vision](docs/product/vision.md) · [Requirements](docs/product/requirements.md) |
| Plan a new installation | [Storage and deployment](deploy/README.md) |
| Bring music from the previous Java edition | [Migration plan](docs/guides/migration.md) |
| Follow technical decisions | [Architecture](docs/architecture/overview.md) and [decision records](docs/adr/README.md) |
| Review specifications and test results | [Project handbook](docs/README.md) · [Engineering notes](docs/development/README.md) |
| Report a security concern | [Private reporting](SECURITY.md) |

Engineering specifications are currently in Simplified Chinese. The public guides are available in both languages.

## Try the service locally

You need Git, Python 3.9+, sqlc v1.31.1, Go 1.26.12. Run the [project checks](docs/development/README.md) from the repository root. Once they pass, start the service with a fresh temporary directory.

```sh
./scripts/check.sh
EASYMUSIC_DATA_DIR="$(mktemp -d)" server/bin/easymusic
```

Run `curl http://127.0.0.1:8080/v1/health` in another terminal. Expect `{"ready":true}` when the service is ready. Press Ctrl+C in the server terminal to stop it. For the full first-play regression, run `./scripts/local.sh --media test_first_play` with a local Linux image containing FFmpeg and ffprobe. The [engineering record](docs/development/p1-first-play.md) also gives the isolated P0 replay commands.

## Play an original track

Sign in as a member and request `GET /v1/audio/{id}` for a track in the shared catalog. `HEAD` gives you the media type, length and strong ETag. To resume a download, send a byte `Range` with the previous ETag in `If-Range`. A stale `If-Range` makes the server ignore the entire range, including invalid ranges or requests for more than eight ranges. Check the response body against `Content-Length`. Append a complete matching `206 Partial Content` response or replace the partial file with a complete `200 OK` response. Administrator previews use the same availability rules. See the [original audio API](api/openapi/README.md#正式原音读取).

[Apache License 2.0](LICENSE) · [Third-party materials](THIRD_PARTY.md)
