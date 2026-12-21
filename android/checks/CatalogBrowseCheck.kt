import app.easymusic.android.catalog.CatalogApiClient
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.catalog.CatalogGroupKind
import app.easymusic.android.catalog.CatalogPageOutcome
import app.easymusic.android.catalog.CatalogQueryValidator
import app.easymusic.android.catalog.SearchQueryValidation
import app.easymusic.android.catalog.TrackFilter
import app.easymusic.android.catalog.collectPlayableTracks
import app.easymusic.android.catalog.collectRootFolders
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.security.ByteCipher
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.LogLevel
import app.easymusic.android.security.LogSink
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SessionApiClient
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.ui.loadRecentTracks
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class CatalogTestCipher : ByteCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray =
        ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x3C).toByte() }

    override fun decrypt(ciphertext: ByteArray): ByteArray =
        ByteArray(ciphertext.size) { i -> (ciphertext[i].toInt() xor 0x3C).toByte() }
}

private class CatalogRecordingSink : LogSink {
    val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    override fun log(level: LogLevel, tag: String, message: String) {
        lines.add("[$level/$tag] $message")
    }
}

private fun testAddr(raw: String): ServerAddress =
    (ServerAddress.parse(raw) as ServerAddressResult.Valid).address

private fun testServer(url: String, instanceId: String): DetectedServer = DetectedServer(
    address = testAddr(url),
    apiVersion = "v1",
    serverVersion = "0.1.0-test",
    audio = true,
    transcode = true,
    relay = false,
    instanceId = instanceId,
)

private fun testTrack(id: String, title: String, artist: String = "艺人甲", album: String = "专辑一"): MemberTrack =
    MemberTrack(
        id = id,
        copies = 1L,
        status = "active",
        metadata = CatalogMetadata(
            title = CatalogText(title, "embedded"),
            artists = CatalogNames(listOf(artist), "embedded"),
            album = CatalogText(album, "embedded"),
            albumArtists = CatalogNames(listOf(artist), "embedded"),
            disc = CatalogNumber(1L, "embedded"),
            track = CatalogNumber(1L, "embedded"),
            genre = CatalogText("流行", "embedded"),
            lyrics = null,
            cover = null,
        ),
    )

private class MinimalAuthClient : SessionApiClient {
    override fun login(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        username: String,
        password: String,
        deviceName: String,
    ): ApiCallResult<AuthSessionResponse> {
        val uid = if (address.host.contains("alpha")) "u_alpha_$username" else "u_beta_$username"
        return ApiCallResult.Success(
            AuthSessionResponse(
                user = AuthUser(uid, username, username, "member", "active", null),
                session = SessionMeta(
                    id = "sess_$uid",
                    transport = "bearer",
                    deviceName = deviceName,
                    accessExpiresAt = "2026-12-20T00:00:00Z",
                    refreshExpiresAt = "2027-01-20T00:00:00Z",
                    absoluteExpiresAt = "2027-06-20T00:00:00Z",
                ),
                accessToken = "tok_access_${uid}_1234567890",
                refreshToken = "tok_refresh_${uid}_1234567890",
                csrfToken = null,
            )
        )
    }

    override fun refresh(address: ServerAddress, cleartextConfirmedOrigin: String?, refreshToken: String): ApiCallResult<AuthSessionResponse> =
        ApiCallResult.Failure(ApiError.Unauthorized("invalid_refresh", "unused"))

    override fun me(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String): ApiCallResult<CurrentAuthResponse> =
        ApiCallResult.Failure(ApiError.HttpFailure(501, "unused", "unused"))

    override fun listTracks(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, limit: Int): ApiCallResult<MemberTrackPage> =
        ApiCallResult.Success(MemberTrackPage(emptyList(), null, 0L))

    override fun searchTracks(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, query: String, limit: Int): ApiCallResult<MemberSearchPage> =
        ApiCallResult.Success(MemberSearchPage(emptyList(), null, false))

    override fun logout(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String): ApiCallResult<Unit> =
        ApiCallResult.Success(Unit)

    override fun listSessions(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, limit: Int, cursor: String?): ApiCallResult<SessionPage> =
        ApiCallResult.Success(SessionPage(emptyList(), null))

    override fun revokeSession(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, sessionId: String): ApiCallResult<Unit> =
        ApiCallResult.Success(Unit)

    override fun changePassword(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, currentPassword: String, newPassword: String): ApiCallResult<AuthSessionResponse> =
        ApiCallResult.Failure(ApiError.HttpFailure(501, "unused", "unused"))
}

private class FakeCatalogApiClient : CatalogApiClient {
    var revision = 1
    var cursorEpoch = 1
    val tracksRev1 = listOf(
        testTrack("0000000000000000000000000000000000000000000000000000000000000001", "晴天 重庆", "周杰伦", "叶惠美"),
        testTrack("0000000000000000000000000000000000000000000000000000000000000002", "晴天 台北", "周杰伦", "叶惠美"),
        testTrack("0000000000000000000000000000000000000000000000000000000000000003", "夜曲 重庆", "周杰伦", "十一月的萧邦"),
        testTrack("0000000000000000000000000000000000000000000000000000000000000004", "七里香", "周杰伦", "七里香"),
        testTrack("0000000000000000000000000000000000000000000000000000000000000005", "山城夜色", "林俊杰", "江南"),
    )
    val tracksRev2 = listOf(
        testTrack("0000000000000000000000000000000000000000000000000000000000000000", "新增第一首", "新艺人", "新专辑"),
    ) + tracksRev1

    val searchCallCount = AtomicInteger(0)
    var slowSearchEntered: CountDownLatch? = null
    var slowSearchGate: CountDownLatch? = null
    var simulateSearchTimeout = false
    var failFolderTracks = false

    override fun listTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int,
        cursor: String?,
        filter: TrackFilter,
    ): ApiCallResult<MemberTrackPage> {
        if (failFolderTracks && filter.folderId != null) {
            return ApiCallResult.Failure(ApiError.HttpFailure(503, "folder_tracks_unavailable", "暂时无法加载文件夹曲目"))
        }
        val dataset = if (revision == 1) tracksRev1 else tracksRev2
        val filtered = when {
            filter.artistId == "artist_lin" -> dataset.filter { it.metadata.artists?.value?.contains("林俊杰") == true }
            filter.albumId == "album_same_a" -> tracksRev1.take(2)
            filter.albumId == "album_same_b" -> tracksRev1.takeLast(1)
            else -> dataset
        }
        val offset = parseCursor(cursor) ?: return cursorError(cursor)
        val pageItems = filtered.drop(offset).take(limit)
        val nextOffset = offset + pageItems.size
        val nextCursor = if (nextOffset < filtered.size) "e${cursorEpoch}_r${revision}_o${nextOffset}" else null
        return ApiCallResult.Success(MemberTrackPage(pageItems, nextCursor, filtered.size.toLong()))
    }

    override fun searchTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        query: String,
        limit: Int,
        cursor: String?,
        fuzzy: Boolean,
    ): ApiCallResult<MemberSearchPage> {
        searchCallCount.incrementAndGet()
        if (simulateSearchTimeout) {
            return ApiCallResult.Failure(ApiError.HttpFailure(503, "search_timeout", "搜索超时，请缩小范围重试"))
        }
        slowSearchEntered?.countDown()
        slowSearchGate?.await(5, TimeUnit.SECONDS)

        val offset = parseCursor(cursor) ?: return cursorError(cursor)
        val dataset = if (revision == 1) tracksRev1 else tracksRev2
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val matched = dataset.filter { track ->
            val hay = buildString {
                append(track.metadata.title.value.lowercase())
                append(' ')
                append(track.metadata.artists?.value?.joinToString(" ")?.lowercase().orEmpty())
                append(' ')
                append(track.metadata.album?.value?.lowercase().orEmpty())
            }
            words.all { w -> hay.contains(w) }
        }
        val pageItems = matched.drop(offset).take(limit)
        val nextOffset = offset + pageItems.size
        val nextCursor = if (nextOffset < matched.size) "e${cursorEpoch}_r${revision}_o${nextOffset}" else null
        return ApiCallResult.Success(MemberSearchPage(pageItems, nextCursor, truncated = fuzzy && matched.size > 1))
    }

    override fun listGroups(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        kind: CatalogGroupKind,
        limit: Int,
        cursor: String?,
        parentId: String?,
    ): ApiCallResult<MemberCatalogGroupPage> {
        val offset = parseCursor(cursor) ?: return cursorError(cursor)
        val groups = when (kind) {
            CatalogGroupKind.ARTIST -> listOf(
                MemberCatalogGroup("artist_jay", "周杰伦", 4L, null, null, null, null),
                MemberCatalogGroup("artist_lin", "林俊杰", 1L, null, null, null, null),
            )
            CatalogGroupKind.ALBUM -> listOf(
                MemberCatalogGroup("album_same_a", "同名专辑", 2L, listOf("周杰伦"), null, null, null),
                MemberCatalogGroup("album_same_b", "同名专辑", 1L, listOf("林俊杰"), null, null, null),
            )
            CatalogGroupKind.FOLDER -> if (parentId == null) {
                listOf(MemberCatalogGroup("folder_root", "source-1", 5L, null, "source-1", "", null))
            } else {
                listOf(MemberCatalogGroup("folder_sub", "Mandopop", 3L, null, "source-1", "Mandopop", parentId))
            }
            else -> emptyList()
        }
        val pageItems = groups.drop(offset).take(limit)
        val nextOffset = offset + pageItems.size
        val nextCursor = if (nextOffset < groups.size) "e${cursorEpoch}_r${revision}_o${nextOffset}" else null
        return ApiCallResult.Success(MemberCatalogGroupPage(pageItems, nextCursor, groups.size.toLong()))
    }

    override fun getTrackDetail(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
    ): ApiCallResult<MemberTrack> {
        val found = (if (revision == 1) tracksRev1 else tracksRev2).firstOrNull { it.id == trackId }
            ?: return ApiCallResult.Failure(ApiError.HttpFailure(404, "not_found", "曲目不存在"))
        return ApiCallResult.Success(found)
    }

    private fun parseCursor(cursor: String?): Int? {
        if (cursor == null) return 0
        val parts = cursor.split("_")
        if (parts.size != 3) return null
        val epoch = parts[0].removePrefix("e").toIntOrNull() ?: return null
        val rev = parts[1].removePrefix("r").toIntOrNull() ?: return null
        val offset = parts[2].removePrefix("o").toIntOrNull() ?: return null
        if (epoch != cursorEpoch || rev != revision) return null
        return offset
    }

    private fun cursorError(cursor: String?): ApiCallResult.Failure {
        val parts = cursor.orEmpty().split("_")
        val epoch = parts.getOrNull(0)?.removePrefix("e")?.toIntOrNull()
        return if (epoch != null && epoch != cursorEpoch) {
            // 模拟服务端重启后 HMAC cursorKey 变更返回 400 invalid_request
            ApiCallResult.Failure(ApiError.HttpFailure(400, "invalid_request", "曲库查询参数无效"))
        } else {
            // 模拟曲库投影变更返回 400 stale_cursor
            ApiCallResult.Failure(ApiError.HttpFailure(400, "stale_cursor", "曲库已更新，请重新查询"))
        }
    }
}

private fun checkRecentTracksRecovery() {
    val track = testTrack("a".repeat(64), "最近播放")
    val record = PlayEventRecord("event-1", track.id, "2026-12-20T00:00:00Z", "2026-12-20T00:00:01Z")
    val page = PlayEventPage(listOf(record, record.copy(eventId = "event-2")), null, 2)
    var failureStatus: Int? = 503
    var detailCalls = 0
    fun load() = loadRecentTracks(
        loadHistory = { ScopedCallResult.Success(page) },
        loadTrack = {
            detailCalls++
            val status = failureStatus
            if (status == null) ScopedCallResult.Success(track)
            else ScopedCallResult.Failure(ApiError.HttpFailure(status, "fixture", "测试故障"))
        },
        checkActive = {},
    )
    repeat(2) {
        val result = load()
        check(result is ScopedCallResult.Failure && (result.error as ApiError.HttpFailure).status == 503)
    }
    check(detailCalls == 2)
    failureStatus = null
    val recovered = load() as ScopedCallResult.Success
    check(recovered.value.single().trackId == track.id && detailCalls == 3)
    failureStatus = 404
    check((load() as ScopedCallResult.Success).value.isEmpty())
    failureStatus = 410
    check((load() as ScopedCallResult.Success).value.isEmpty())
    println("最近播放详情持续 503、恢复、去重和明确缺失检查通过")
}

fun main() {
    checkRecentTracksRecovery()
    val rootDir = Files.createTempDirectory("em-p205-catalog-check-").toFile()
    try {
        val sink = CatalogRecordingSink()
        val logger = SanitizedLogger(sink = sink)
        val coordinator = SessionCoordinator(
            rootDir = rootDir,
            apiClient = MinimalAuthClient(),
            credentialStore = CredentialStore(rootDir, CatalogTestCipher(), logger),
            partitionStorage = PartitionStorage(rootDir),
            logger = logger,
            backendIdentity = { _, _ -> true },
        )
        val catalogApi = FakeCatalogApiClient()
        val browser = CatalogBrowser(coordinator = coordinator, apiClient = catalogApi, logger = logger)

        // 1. 查询校验：空白、超 100 字符、超 8 词与模糊搜索约束
        check(CatalogQueryValidator.validate("   ", fuzzy = false) is SearchQueryValidation.Invalid)
        check(CatalogQueryValidator.validate("a".repeat(101), fuzzy = false) is SearchQueryValidation.Invalid)
        check(CatalogQueryValidator.validate("1 2 3 4 5 6 7 8 9", fuzzy = false) is SearchQueryValidation.Invalid)
        val multiValid = CatalogQueryValidator.validate("  周杰伦   重庆 ", fuzzy = true)
        check(multiValid is SearchQueryValidation.Valid && multiValid.normalizedQuery == "周杰伦 重庆" && !multiValid.effectiveFuzzy) {
            "多词检索应自动归一化并禁用模糊匹配: $multiValid"
        }
        val shortFuzzy = CatalogQueryValidator.validate("abc", fuzzy = true)
        check(shortFuzzy is SearchQueryValidation.Valid && !shortFuzzy.effectiveFuzzy) {
            "少于 4 字符的单词不应开启模糊匹配: $shortFuzzy"
        }
        val longFuzzy = CatalogQueryValidator.validate("chongqing", fuzzy = true)
        check(longFuzzy is SearchQueryValidation.Valid && longFuzzy.effectiveFuzzy) {
            "至少 4 字符的单词允许模糊匹配: $longFuzzy"
        }

        // 登录双后台 A 与 B
        val loginA = coordinator.loginAndSaveServer(
            server = testServer("https://alpha.example", "inst_alpha_001"),
            cleartextConfirmedOrigin = null,
            username = "alice",
            password = "SecretPassword!1",
        ) as LoginOutcome.Success
        val snapA = loginA.snapshot
        val profileA = snapA.activeServer!!

        val loginB = coordinator.loginAndSaveServer(
            server = testServer("https://beta.example", "inst_beta_002"),
            cleartextConfirmedOrigin = null,
            username = "bob",
            password = "SecretPassword!2",
        ) as LoginOutcome.Success
        val snapB = loginB.snapshot
        val profileB = snapB.activeServer!!

        // 2. 在后台 B 搜索，记录搜索历史
        val bSearch = browser.searchTracksPage(snapB.epoch, profileB, "山城", fuzzy = false, limit = 2, cursor = null)
        check(bSearch is CatalogPageOutcome.Loaded && bSearch.items.size == 1)
        check(coordinator.currentSnapshot().searchHistory == listOf("山城"))

        // 切回后台 A：执行多词分页检索（2 条/页）
        val switchedA = coordinator.switchServer(profileA.instanceId)
        val page1 = browser.searchTracksPage(switchedA.epoch, switchedA.activeServer!!, "周杰伦 重庆", fuzzy = false, limit = 1, cursor = null)
        check(page1 is CatalogPageOutcome.Loaded && page1.items.size == 1 && page1.nextCursor != null && !page1.staleReloaded) {
            "多词检索第 1 页应命中并带游标: $page1"
        }
        val page2 = browser.searchTracksPage(switchedA.epoch, switchedA.activeServer!!, "周杰伦 重庆", fuzzy = false, limit = 1, cursor = page1.nextCursor)
        check(page2 is CatalogPageOutcome.Loaded && page2.items.size == 1 && page2.nextCursor == null && !page2.staleReloaded) {
            "多词检索第 2 页应续页完成: $page2"
        }
        val combinedSearchIds = (page1.items + page2.items).map { it.id }
        check(combinedSearchIds.distinct().size == 2) { "多词分页不应有重复或漏项: $combinedSearchIds" }
        // 翻页不应重复写入搜索历史
        check(coordinator.currentSnapshot().searchHistory == listOf("周杰伦 重庆")) {
            "仅第 1 页写入搜索历史，实际=${coordinator.currentSnapshot().searchHistory}"
        }

        // 3. 过期游标（400 stale_cursor）：曲库变更后继续翻页，应自动从首页重读
        val browseP1 = browser.loadTracksPage(switchedA.epoch, switchedA.activeServer!!, TrackFilter(), limit = 2, cursor = null)
        check(browseP1 is CatalogPageOutcome.Loaded && browseP1.items.size == 2 && browseP1.nextCursor != null)
        catalogApi.revision = 2
        val staleRes = browser.loadTracksPage(switchedA.epoch, switchedA.activeServer!!, TrackFilter(), limit = 2, cursor = browseP1.nextCursor)
        check(staleRes is CatalogPageOutcome.Loaded && staleRes.staleReloaded && staleRes.items.first().metadata.title.value == "新增第一首" && staleRes.total == 6L) {
            "遇到 stale_cursor 必须自动从第 1 页重读最新曲库: $staleRes"
        }

        // 4. 服务重启导致游标密钥失效（400 invalid_request + 非空 cursor）：同样自动从首页重读
        catalogApi.cursorEpoch = 2
        val restartStaleRes = browser.loadTracksPage(switchedA.epoch, switchedA.activeServer!!, TrackFilter(), limit = 2, cursor = staleRes.nextCursor)
        check(restartStaleRes is CatalogPageOutcome.Loaded && restartStaleRes.staleReloaded && restartStaleRes.items.size == 2) {
            "服务端重启导致游标失效必须自动从第 1 页重读: $restartStaleRes"
        }

        // 播放全部仅在跨页读取完成后交付，保留曲序，去重且略过不可播项。
        val albumTracks = (1..25).map { i ->
            testTrack("album-item-$i", "同名歌曲").let {
                it.copy(metadata = it.metadata.copy(disc = CatalogNumber(if (i <= 12) 1 else 2, "embedded"),
                    track = CatalogNumber(((i - 1) % 12 + 1).toLong(), "embedded")))
            }
        }
        val first = albumTracks.take(12)
        val all = collectPlayableTracks(first, "second") { cursor ->
            when (cursor) {
                "second" -> CatalogPageOutcome.Loaded(albumTracks.subList(11, 24), "third")
                "third" -> CatalogPageOutcome.Loaded(listOf(albumTracks.last()), null)
                else -> error("收到非预期游标")
            }
        }
        check(all is CatalogPageOutcome.Loaded && all.items.map { it.id } == albumTracks.map { it.id })
        val unavailable = albumTracks[12].copy(status = "unavailable")
        val recovered = collectPlayableTracks(first, "old") { cursor ->
            when (cursor) {
                "old" -> CatalogPageOutcome.Loaded(listOf(unavailable, albumTracks.last()), "new", staleReloaded = true)
                "new" -> CatalogPageOutcome.Loaded(listOf(albumTracks[23]), null)
                else -> error("收到非预期游标")
            }
        }
        check(recovered is CatalogPageOutcome.Loaded && recovered.items == listOf(albumTracks.last(), albumTracks[23]))
        check(collectPlayableTracks(first, "loop") { CatalogPageOutcome.Loaded(emptyList(), "loop") } is CatalogPageOutcome.Failure)
        check(collectPlayableTracks(first, "fail") { CatalogPageOutcome.Failure("分页失败") } is CatalogPageOutcome.Failure)
        check(collectPlayableTracks(first, "stale") { CatalogPageOutcome.StaleDiscarded } == CatalogPageOutcome.StaleDiscarded)
        val cancelled = runCatching { collectPlayableTracks(first, "next") { throw java.util.concurrent.CancellationException() } }
        check(cancelled.exceptionOrNull() is java.util.concurrent.CancellationException)
        println("曲库完整分页播放、双碟顺序、去重、不可用、失效游标和取消检查通过")

        // 5. 分组浏览与文件夹层级浏览
        val artistsPage = browser.loadGroupsPage(switchedA.epoch, switchedA.activeServer!!, CatalogGroupKind.ARTIST, parentId = null, limit = 1, cursor = null)
        check(artistsPage is CatalogPageOutcome.Loaded && artistsPage.items.size == 1 && artistsPage.nextCursor != null)
        val sameName = browser.loadGroupsPage(switchedA.epoch, switchedA.activeServer!!, CatalogGroupKind.ALBUM)
        check(sameName is CatalogPageOutcome.Loaded && sameName.items.map { it.name }.distinct().size == 1 && sameName.items.map { it.id }.distinct().size == 2)
        val firstAlbum = browser.loadTracksPage(switchedA.epoch, switchedA.activeServer!!, TrackFilter(albumId = sameName.items[0].id))
        val secondAlbum = browser.loadTracksPage(switchedA.epoch, switchedA.activeServer!!, TrackFilter(albumId = sameName.items[1].id))
        check(firstAlbum is CatalogPageOutcome.Loaded && secondAlbum is CatalogPageOutcome.Loaded &&
            firstAlbum.items.size == 2 && secondAlbum.items.size == 1 &&
            firstAlbum.items.none { first -> secondAlbum.items.any { it.id == first.id } })
        println("同名专辑按不同服务端 ID 查询，不合并曲序")
        val foldersRoot = browser.loadGroupsPage(switchedA.epoch, switchedA.activeServer!!, CatalogGroupKind.FOLDER, parentId = null, limit = 10, cursor = null)
        check(foldersRoot is CatalogPageOutcome.Loaded && foldersRoot.items.single().id == "folder_root")
        val root = MemberCatalogGroup("root", "根", 7L, null, "alias", "", null)
        val root2 = MemberCatalogGroup("root2", "另一根", 1L, null, "alias2", "", null)
        val child = MemberCatalogGroup("child", "子目录", 3L, null, "alias", "child", "root")
        val rootsOnly = collectRootFolders { cursor ->
            when (cursor) {
                null -> CatalogPageOutcome.Loaded(listOf(child), "next")
                "next" -> CatalogPageOutcome.Loaded(listOf(root, root2), null)
                else -> error("收到非预期游标")
            }
        }
        check(rootsOnly is CatalogPageOutcome.Loaded && rootsOnly.items == listOf(root, root2) && rootsOnly.total == 2L)
        check(collectRootFolders { CatalogPageOutcome.Loaded(listOf(child), "loop") } is CatalogPageOutcome.Failure)
        println("未筛选目录分页只保留真实根目录，子目录及目录树曲目独立浏览")
        val foldersChild = browser.loadGroupsPage(switchedA.epoch, switchedA.activeServer!!, CatalogGroupKind.FOLDER, parentId = "folder_root", limit = 10, cursor = null)
        check(foldersChild is CatalogPageOutcome.Loaded && foldersChild.items.single().relativePath == "Mandopop")

        // 子文件夹可读但曲目加载失败时，重试前必须保留明确的失败结果。
        catalogApi.failFolderTracks = true
        val (folderGroups, failedFolderTracks) = browser.loadFolderPage(switchedA.epoch, switchedA.activeServer!!, "folder_root")
        check(folderGroups is CatalogPageOutcome.Loaded)
        check(failedFolderTracks is CatalogPageOutcome.Failure && failedFolderTracks.errorCode == "folder_tracks_unavailable")
        catalogApi.failFolderTracks = false
        val (_, recoveredFolderTracks) = browser.loadFolderPage(switchedA.epoch, switchedA.activeServer!!, "folder_root")
        check(recoveredFolderTracks is CatalogPageOutcome.Loaded && recoveredFolderTracks.items.isNotEmpty())

        // 6. 搜索超时提示（503 search_timeout）
        catalogApi.simulateSearchTimeout = true
        val timeoutRes = browser.searchTracksPage(switchedA.epoch, switchedA.activeServer!!, "周杰伦", fuzzy = false, limit = 20, cursor = null)
        check(timeoutRes is CatalogPageOutcome.Failure && timeoutRes.errorCode == "search_timeout") {
            "503 search_timeout 应透传精确错误码: $timeoutRes"
        }
        catalogApi.simulateSearchTimeout = false

        // 7. 清空当前后台（A）搜索历史，绝不影响其他后台（B）
        val clearedA = coordinator.clearActiveSearchHistory()
        check(clearedA.searchHistory.isEmpty()) { "后台 A 搜索历史应已清空" }
        val restoredSearch = browser.searchTracksPage(
            switchedA.epoch, switchedA.activeServer!!, "周杰伦", recordHistory = false,
        )
        check(restoredSearch is CatalogPageOutcome.Loaded && coordinator.currentSnapshot().searchHistory.isEmpty()) {
            "返回曲库重读当前查询时不得恢复已清空的搜索历史"
        }
        val backToB = coordinator.switchServer(profileB.instanceId)
        check(backToB.searchHistory == listOf("山城")) {
            "清空后台 A 历史不得影响后台 B 历史，实际=${backToB.searchHistory}"
        }

        // 8. 迟到搜索响应在切换后台后丢弃且不污染新后台历史
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        catalogApi.slowSearchEntered = entered
        catalogApi.slowSearchGate = gate
        val pool = Executors.newSingleThreadExecutor()
        try {
            val slowFuture = pool.submit(Callable {
                browser.searchTracksPage(backToB.epoch, backToB.activeServer!!, "迟到多词 搜索", fuzzy = false, limit = 20, cursor = null)
            })
            check(entered.await(3, TimeUnit.SECONDS))
            val switchedBackA = coordinator.switchServer(profileA.instanceId)
            gate.countDown()
            val slowOutcome = slowFuture.get(5, TimeUnit.SECONDS)
            check(slowOutcome is CatalogPageOutcome.StaleDiscarded) { "切换后台后的迟到搜索必须丢弃: $slowOutcome" }
            check(switchedBackA.searchHistory.isEmpty() && coordinator.currentSnapshot().searchHistory.isEmpty()) {
                "迟到搜索不得污染后台 A 搜索历史"
            }
            val verifyB = coordinator.switchServer(profileB.instanceId)
            check(verifyB.searchHistory == listOf("山城")) {
                "已丢弃的迟到搜索不得写入后台 B 搜索历史"
            }
        } finally {
            catalogApi.slowSearchEntered = null
            catalogApi.slowSearchGate = null
            pool.shutdownNow()
        }

        // 9. 日志不含明文搜索词或凭据
        for (line in sink.lines) {
            check(!line.contains("周杰伦") && !line.contains("tok_access_") && !line.contains("SecretPassword")) {
                "日志不得泄露搜索词或凭据: $line"
            }
        }

        println("CatalogBrowseCheck PASSED (10 scenarios)")
    } finally {
        rootDir.deleteRecursively()
    }
}
