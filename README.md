# EasyMusic

**English** · [简体中文](README.zh-CN.md) · [Roadmap](docs/product/roadmap.md) · [Contributing](CONTRIBUTING.md)

EasyMusic is a self-hosted music project for households and small groups. Point a server at your music, share one catalog, and let each listener keep their own favorites, playlists and listening history.

> **[P0 validation](docs/specs/p0.md) reviewed (conditional Go to P1).** Core feasibility passed, pure-Go SQLite was selected ([ADR 0008](docs/adr/0008-sqlite-driver.md)), and remaining performance/environment gaps are tracked in [P0-12](docs/development/p0-decision.md). The loopback prototype is for synthetic data only; Android builds and a published container are still planned.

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

Run `./scripts/check.sh` from the repository root with Git, Python 3.9+, sqlc v1.31.1, Go 1.26.12 and a C compiler for the SQLite comparison. It checks documents, builds the prototype and tests real HTTP requests. Start it with `server/bin/p0 -data "$(mktemp -d)"` and check `curl http://127.0.0.1:8080/v1/health`. Stop with Ctrl+C.

[Apache License 2.0](LICENSE) · [Third-party materials](THIRD_PARTY.md)
