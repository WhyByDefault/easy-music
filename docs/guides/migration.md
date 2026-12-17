# Bringing music from the Java edition

[简体中文](migration.zh-CN.md) · [Deployment plan](../../deploy/README.md)

**Synthetic tests only.** The [P0 preview](../development/README.md) is not approved for real libraries. Keep the previous installation available and do not modify its database or media.

1. Prepare a read-only view of the music roots. Include finalized audio in the hidden `.easymusic/uploads/` and `.easymusic/imports/` folders. Exclude staging, external staging, generated cover directories and symbolic links.
2. Preview the sources. Compare file counts, unique audio fingerprints, duplicates, unsupported formats, missing mounts and parsing errors. A preview must not publish tracks or move files.
3. Review every source before confirming. Files that were manually hidden in the previous library can reappear. Their previous visibility cannot be inferred from the files.
4. After import, compare source checksums, unique track counts and sample playback. Keep the old installation intact until acceptance is complete.

Embedded tags, embedded lyrics and artwork, and matching sidecar LRC files can be read again. The new catalog assigns new IDs. Old accounts, playlists, favorites, events, manual changes stored only in the database and previous app downloads are not imported. The new Android app will install separately.

If the results differ, stop and investigate in the new environment. Reopen the previous installation to keep listening. Do not point the old service at the new database.
