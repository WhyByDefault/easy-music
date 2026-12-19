package app.easymusic.android.catalog

import MemberTrack

enum class CatalogBrowseTab(val label: String) {
    TRACKS("曲目"),
    ARTISTS("艺人"),
    ALBUMS("专辑"),
    GENRES("流派"),
    FOLDERS("文件夹"),
}

enum class CatalogGroupKind(
    val pathSegment: String,
    val filterParam: String,
    val label: String,
) {
    ARTIST("artists", "artistId", "艺人"),
    ALBUM("albums", "albumId", "专辑"),
    GENRE("genres", "genreId", "流派"),
    FOLDER("folders", "folderId", "文件夹"),
}

data class TrackFilter(
    val artistId: String? = null,
    val albumId: String? = null,
    val genreId: String? = null,
    val folderId: String? = null,
) {
    val isEmpty: Boolean
        get() = artistId.isNullOrBlank() &&
            albumId.isNullOrBlank() &&
            genreId.isNullOrBlank() &&
            folderId.isNullOrBlank()
}

sealed interface SearchQueryValidation {
    data class Valid(
        val normalizedQuery: String,
        val words: List<String>,
        val effectiveFuzzy: Boolean,
        val fuzzyHint: String? = null,
    ) : SearchQueryValidation

    data class Invalid(val detail: String) : SearchQueryValidation
}

/**
 * 与服务端 /v1/catalog/search 契约保持一致的检索词校验器：
 * - 最多 100 个 Unicode 字符、1–8 个空格分词；
 * - 模糊搜索（fuzzy=1）仅支持单个至少 4 字符的词；不满足时自动回落普通多词检索。
 */
object CatalogQueryValidator {
    const val MAX_QUERY_CODE_POINTS = 100
    const val MAX_QUERY_WORDS = 8
    const val MIN_FUZZY_CODE_POINTS = 4

    fun validate(rawQuery: String, fuzzy: Boolean): SearchQueryValidation {
        val rawLength = rawQuery.codePointCount(0, rawQuery.length)
        if (rawLength > MAX_QUERY_CODE_POINTS) {
            return SearchQueryValidation.Invalid("搜索词过长，最多支持 $MAX_QUERY_CODE_POINTS 个字符")
        }
        val words = rawQuery.trim()
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
        if (words.isEmpty()) {
            return SearchQueryValidation.Invalid("请输入歌名、艺人、专辑或拼音关键词")
        }
        if (words.size > MAX_QUERY_WORDS) {
            return SearchQueryValidation.Invalid("最多支持 $MAX_QUERY_WORDS 个空格分隔的关键词")
        }
        val normalized = words.joinToString(" ")
        val canFuzzy = words.size == 1 && normalized.codePointCount(0, normalized.length) >= MIN_FUZZY_CODE_POINTS
        val effectiveFuzzy = fuzzy && canFuzzy
        val hint = if (fuzzy && !canFuzzy) {
            "近似匹配仅适用于不少于 4 个字符的单个词，已按普通搜索执行"
        } else {
            null
        }
        return SearchQueryValidation.Valid(
            normalizedQuery = normalized,
            words = words,
            effectiveFuzzy = effectiveFuzzy,
            fuzzyHint = hint,
        )
    }

    fun supportsFuzzy(rawQuery: String): Boolean {
        val words = rawQuery.trim().split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        if (words.size != 1) return false
        val w = words[0]
        return w.codePointCount(0, w.length) >= MIN_FUZZY_CODE_POINTS
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
}

sealed interface CatalogPageOutcome<out T> {
    data class Loaded<T>(
        val items: List<T>,
        val nextCursor: String?,
        val total: Long? = null,
        val truncated: Boolean = false,
        val staleReloaded: Boolean = false,
        val notice: String? = null,
    ) : CatalogPageOutcome<T>

    data class Failure(
        val detail: String,
        val errorCode: String? = null,
        val requestId: String? = null,
        val reauthRequired: Boolean = false,
    ) : CatalogPageOutcome<Nothing>

    data object StaleDiscarded : CatalogPageOutcome<Nothing>
}

/**
 * 将下一页曲目合并至当前列表，保持服务端排序并防止重复 ID。
 */
fun mergeTrackPages(existing: List<MemberTrack>, incoming: List<MemberTrack>): List<MemberTrack> {
    if (existing.isEmpty()) return incoming
    if (incoming.isEmpty()) return existing
    val seen = HashSet<String>(existing.size + incoming.size)
    val merged = ArrayList<MemberTrack>(existing.size + incoming.size)
    for (item in existing) {
        if (seen.add(item.id)) merged.add(item)
    }
    for (item in incoming) {
        if (seen.add(item.id)) merged.add(item)
    }
    return merged
}
