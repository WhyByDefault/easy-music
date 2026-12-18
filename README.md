# EasyMusic

**English** · [简体中文](README.zh-CN.md) · [Roadmap](docs/product/roadmap.md) · [Contributing](CONTRIBUTING.md)

EasyMusic is a self-hosted music project for households and small groups. Point a server at your music, share one catalog, and let each listener keep their own favorites, playlists and listening history.

> **The [P1 core service](docs/specs/p1.md) is in development. Phase acceptance is pending.** Work is underway on [server startup and storage recovery](https://github.com/yongchangsong/easy-music/issues/14). The [P0 review](docs/development/p0-decision.md) approved the move to P1 with additional performance and environment testing required. Android builds and public container images are still planned.

## What we are building

- **One small server.** Go, SQLite and an embedded web administration console. The container will include FFmpeg and ffprobe. A music folder can stay on a NAS.
- **Native playback.** Android first, with background playback, synchronized lyrics, offline downloads and account switching. iOS, macOS and Windows are planned later.
- **Local ownership.** Administrators create accounts. Core playback works on a local network without a vendor account. Telemetry is off by default.
- **Optional imports.** Text playlists use the local catalog. An independently configured AudioRelay service can supply external search, playlist parsing and imports.

## Where to start

| Goal | Read |
| --- | --- |
| Plan a new installation | [Storage and deployment](deploy/README.md) |
| Bring music from the previous Java edition | [Migration plan](docs/guides/migration.md) |
| Follow technical decisions | [Architecture](docs/architecture/overview.md) and [decision records](docs/adr/README.md) |
| Review the core service plan | [P1 specification](docs/specs/p1.md) · [Tasks and issues](docs/tasks/p1/README.md) · [P0 archive](docs/tasks/p0/README.md) |
| Report a security concern | [Private reporting](SECURITY.md) |

Engineering specifications are currently in Simplified Chinese. The public guides are available in both languages.

## Try the P1 service locally

You need Git, Python 3.9+, sqlc v1.31.1, Go 1.26.12 and a C compiler for the P0 driver comparison. Run the [project checks](docs/development/README.md) from the repository root. Once they pass, start the service with a fresh temporary directory.

```sh
./scripts/check.sh
EASYMUSIC_DATA_DIR="$(mktemp -d)" server/bin/easymusic
```

Run `curl http://127.0.0.1:8080/v1/health` in another terminal. Expect `{"ready":true}` when the service is ready. Press Ctrl+C in the server terminal to stop it. Use the P0 prototype only with synthetic data and keep its data directory separate from P1.

[Apache License 2.0](LICENSE) · [Third-party materials](THIRD_PARTY.md)
