# EasyMusic

**English** · [简体中文](README.zh-CN.md) · [Roadmap](docs/product/roadmap.md) · [Contributing](CONTRIBUTING.md)

EasyMusic is a self-hosted music project for households and small groups. Point a server at your music, share one catalog, and let each listener keep their own favorites, playlists and listening history.

> **Planning stage.** This repository contains the design and validation plan for the Go rewrite. There is no runnable music server, Android build or published container here yet. The next milestone is [P0](docs/specs/p0.md).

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
| Pick a validation task | [P0 task list](docs/tasks/p0/README.md) |
| Report a security concern | [Private reporting](SECURITY.md) |

Engineering specifications are currently in Simplified Chinese. The public guides are available in both languages.

Run `./scripts/check.sh` from the repository root with Git and Python 3.9+. This checks project documents and task dependencies. It does not run application tests.

[Apache License 2.0](LICENSE) · [Third-party materials](THIRD_PARTY.md)
