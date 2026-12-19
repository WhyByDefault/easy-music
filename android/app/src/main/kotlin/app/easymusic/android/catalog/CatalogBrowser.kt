package app.easymusic.android.catalog

import MemberCatalogGroup
import MemberTrack
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator

/**
 * 成员曲库浏览、多词检索、游标分页与过期游标自动首页重读协调器：
 * - 所有受保护请求经 SessionCoordinator.executeProtected 执行（自动合并 401 续期并丢弃切后台迟到响应）；
 * - 翻页遇到 400 stale_cursor（投影更新）或带游标返回 400 invalid_request（服务端重启游标密钥轮换）时，自动从第 1 页重读；
 * - 搜索历史仅在首页成功且仍处于同一 (epoch, partitionKey) 时写入本账号分区，清空历史不影响其他后台。
 */
class CatalogBrowser(
    private val coordinator: SessionCoordinator,
    private val apiClient: CatalogApiClient,
    private val logger: SanitizedLogger = SanitizedLogger(),
) {

    fun loadTracksPage(
        epoch: Long,
        profile: SavedServerProfile,
        filter: TrackFilter = TrackFilter(),
        limit: Int = DEFAULT_PAGE_LIMIT,
        cursor: String? = null,
    ): CatalogPageOutcome<MemberTrack> {
        val safeLimit = limit.coerceIn(1, 100)
        val firstAttempt = coordinator.executeProtected(epoch, profile) { token ->
            apiClient.listTracks(
                address = profile.address,
                cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                accessToken = token,
                limit = safeLimit,
                cursor = cursor,
                filter = filter,
            )
        }
        return handleCursorPagedResult(
            epoch = epoch,
            profile = profile,
            hadCursor = !cursor.isNullOrBlank(),
            result = firstAttempt,
            reloadFirstPage = {
                coordinator.executeProtected(epoch, profile) { token ->
                    apiClient.listTracks(
                        address = profile.address,
                        cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                        accessToken = token,
                        limit = safeLimit,
                        cursor = null,
                        filter = filter,
                    )
                }
            },
            toLoaded = { page, staleReloaded ->
                CatalogPageOutcome.Loaded(
                    items = page.items,
                    nextCursor = page.nextCursor,
                    total = page.total,
                    staleReloaded = staleReloaded,
                    notice = if (staleReloaded) STALE_CURSOR_RELOAD_NOTICE else null,
                )
            },
        )
    }

    fun searchTracksPage(
        epoch: Long,
        profile: SavedServerProfile,
        rawQuery: String,
        fuzzy: Boolean = false,
        limit: Int = DEFAULT_PAGE_LIMIT,
        cursor: String? = null,
        recordHistory: Boolean = true,
    ): CatalogPageOutcome<MemberTrack> {
        val validation = CatalogQueryValidator.validate(rawQuery, fuzzy)
        if (validation is SearchQueryValidation.Invalid) {
            return CatalogPageOutcome.Failure(detail = validation.detail, errorCode = "invalid_query")
        }
        val valid = validation as SearchQueryValidation.Valid
        val safeLimit = limit.coerceIn(1, 100)
        val hadCursor = !cursor.isNullOrBlank()

        val firstAttempt = coordinator.executeProtected(epoch, profile) { token ->
            apiClient.searchTracks(
                address = profile.address,
                cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                accessToken = token,
                query = valid.normalizedQuery,
                limit = safeLimit,
                cursor = cursor,
                fuzzy = valid.effectiveFuzzy,
            )
        }

        val outcome = handleCursorPagedResult(
            epoch = epoch,
            profile = profile,
            hadCursor = hadCursor,
            result = firstAttempt,
            reloadFirstPage = {
                coordinator.executeProtected(epoch, profile) { token ->
                    apiClient.searchTracks(
                        address = profile.address,
                        cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                        accessToken = token,
                        query = valid.normalizedQuery,
                        limit = safeLimit,
                        cursor = null,
                        fuzzy = valid.effectiveFuzzy,
                    )
                }
            },
            toLoaded = { page, staleReloaded ->
                val notices = buildList {
                    if (staleReloaded) add(STALE_CURSOR_RELOAD_NOTICE)
                    if (page.truncated) add("搜索结果已截断，可缩小关键词范围后重试")
                    if (!valid.fuzzyHint.isNullOrBlank()) add(valid.fuzzyHint)
                }
                CatalogPageOutcome.Loaded(
                    items = page.items,
                    nextCursor = page.nextCursor,
                    total = null,
                    truncated = page.truncated,
                    staleReloaded = staleReloaded,
                    notice = notices.takeIf { it.isNotEmpty() }?.joinToString("；"),
                )
            },
        )

        if (outcome is CatalogPageOutcome.Loaded && !hadCursor && recordHistory) {
            val recorded = coordinator.recordActiveSearchHistory(epoch, profile, valid.normalizedQuery)
            if (recorded == null) {
                return CatalogPageOutcome.StaleDiscarded
            }
        }
        return outcome
    }

    fun loadGroupsPage(
        epoch: Long,
        profile: SavedServerProfile,
        kind: CatalogGroupKind,
        parentId: String? = null,
        limit: Int = DEFAULT_PAGE_LIMIT,
        cursor: String? = null,
    ): CatalogPageOutcome<MemberCatalogGroup> {
        val safeLimit = limit.coerceIn(1, 100)
        val firstAttempt = coordinator.executeProtected(epoch, profile) { token ->
            apiClient.listGroups(
                address = profile.address,
                cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                accessToken = token,
                kind = kind,
                limit = safeLimit,
                cursor = cursor,
                parentId = parentId,
            )
        }
        return handleCursorPagedResult(
            epoch = epoch,
            profile = profile,
            hadCursor = !cursor.isNullOrBlank(),
            result = firstAttempt,
            reloadFirstPage = {
                coordinator.executeProtected(epoch, profile) { token ->
                    apiClient.listGroups(
                        address = profile.address,
                        cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                        accessToken = token,
                        kind = kind,
                        limit = safeLimit,
                        cursor = null,
                        parentId = parentId,
                    )
                }
            },
            toLoaded = { page, staleReloaded ->
                CatalogPageOutcome.Loaded(
                    items = page.items,
                    nextCursor = page.nextCursor,
                    total = page.total,
                    staleReloaded = staleReloaded,
                    notice = if (staleReloaded) STALE_CURSOR_RELOAD_NOTICE else null,
                )
            },
        )
    }

    /** 下钻时分别返回子目录与曲目首页的结果。 */
    fun loadFolderPage(
        epoch: Long,
        profile: SavedServerProfile,
        folderId: String,
    ): Pair<CatalogPageOutcome<MemberCatalogGroup>, CatalogPageOutcome<MemberTrack>?> {
        val groups = loadGroupsPage(epoch, profile, CatalogGroupKind.FOLDER, parentId = folderId)
        val tracks = if (groups is CatalogPageOutcome.Loaded) {
            loadTracksPage(epoch, profile, TrackFilter(folderId = folderId))
        } else {
            null
        }
        return groups to tracks
    }

    fun loadTrackDetail(
        epoch: Long,
        profile: SavedServerProfile,
        trackId: String,
    ): ScopedCallResult<MemberTrack> = coordinator.executeProtected(epoch, profile) { token ->
        apiClient.getTrackDetail(
            address = profile.address,
            cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
            accessToken = token,
            trackId = trackId,
        )
    }

    private fun <P, T> handleCursorPagedResult(
        epoch: Long,
        profile: SavedServerProfile,
        hadCursor: Boolean,
        result: ScopedCallResult<P>,
        reloadFirstPage: () -> ScopedCallResult<P>,
        toLoaded: (P, Boolean) -> CatalogPageOutcome.Loaded<T>,
    ): CatalogPageOutcome<T> {
        return when (result) {
            is ScopedCallResult.StaleDiscarded -> CatalogPageOutcome.StaleDiscarded
            is ScopedCallResult.Success -> toLoaded(result.value, false)
            is ScopedCallResult.Failure -> {
                if (hadCursor && isExpiredCursorError(result.error)) {
                    logger.info(
                        event = "catalog.cursor_expired_reloading",
                        partitionTag = profile.partitionKey.shortTag,
                        errorCode = result.error.code,
                    )
                    when (val reloaded = reloadFirstPage()) {
                        is ScopedCallResult.StaleDiscarded -> CatalogPageOutcome.StaleDiscarded
                        is ScopedCallResult.Success -> toLoaded(reloaded.value, true)
                        is ScopedCallResult.Failure -> CatalogPageOutcome.Failure(
                            detail = reloaded.error.detail,
                            errorCode = reloaded.error.code,
                            requestId = reloaded.error.requestId,
                            reauthRequired = reloaded.reauthRequired,
                        )
                    }
                } else {
                    val friendlyDetail = if (result.error.code == CODE_SEARCH_TIMEOUT) {
                        "搜索超时，请缩小关键词范围后重试"
                    } else {
                        result.error.detail
                    }
                    CatalogPageOutcome.Failure(
                        detail = friendlyDetail,
                        errorCode = result.error.code,
                        requestId = result.error.requestId,
                        reauthRequired = result.reauthRequired,
                    )
                }
            }
        }
    }

    private fun isExpiredCursorError(error: ApiError): Boolean {
        if (error !is ApiError.HttpFailure || error.status != 400) return false
        return error.code == CODE_STALE_CURSOR || error.code == CODE_INVALID_REQUEST
    }

    companion object {
        const val DEFAULT_PAGE_LIMIT = 20
        const val CODE_STALE_CURSOR = "stale_cursor"
        const val CODE_INVALID_REQUEST = "invalid_request"
        const val CODE_SEARCH_TIMEOUT = "search_timeout"
        const val STALE_CURSOR_RELOAD_NOTICE = "曲库已更新或游标已失效，已自动从第 1 页重新加载"
    }
}
