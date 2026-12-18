# Browse and search the shared library

[简体中文](browse-search.zh-CN.md) · [HTTP API](../../api/openapi/README.md#成员浏览与检索)

Sign in to browse tracks, artists, albums, genres and folders. A duet appears under each credited artist. Albums follow disc and track order, with unknown sequence numbers last. Folders show a source alias and relative hierarchy. Tracks added through the administration upload API appear under `uploads`.

Search covers track titles, artists, albums and lyrics. Separate words with spaces, or enter pinyin without tone marks or syllable spaces. For example, use `chongqing` for “重庆” and `cqyy` for “重庆音乐”. Fuzzy search accepts one insertion, deletion or substitution for a single term of at least four characters. Exact hits appear first, followed by prefixes, other direct matches and fuzzy matches. If a search is truncated or times out, narrow the search and try again.

Use the next cursor from the response to continue paging. Start again from the first page if the catalog has changed. When all copies are temporarily offline, the track is marked unavailable. When an administrator delists a track or a scan confirms that all associated copies are missing, the track disappears from browsing, search, track details and its unshared cover.
