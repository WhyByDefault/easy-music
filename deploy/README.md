# Deployment plan

[简体中文](README.zh-CN.md) · [Music migration](../docs/guides/migration.md)

**No image or binary has been published from this repository.** These are planning requirements. Tested installation commands and a Compose template will follow the packaging experiment.

| Prepare | Intended use |
| --- | --- |
| A Linux host, amd64 or arm64 | One Go process serving the API and the embedded admin console |
| A persistent local data directory | SQLite with WAL, settings, uploads, imports and managed metadata. Do not put the database on SMB or NFS |
| Read-only music folders | Existing local or mounted music, including NAS shares |
| Separate writable storage | Temporary files, bounded transcoding cache and backup destination |
| FFmpeg and ffprobe | Included in the planned image. Bare-metal installs will need a separate installation |

One CPU core and 1 GB of memory are a validation target. The planned 20 simultaneous original streams will be measured separately on a two-core, 2 GB reference host. No capacity claim has been verified yet.

Administrators will create all accounts after initial setup. AudioRelay is optional. No external database, vendor login or analytics service is required by the design. Program updates remain under operator control.

The default backup will include the database, business settings, covers, lyrics and metadata. A full backup also includes managed uploads and imports. Back up read-only music folders and deployment secrets separately. Test restores in an isolated location before replacing live data.
