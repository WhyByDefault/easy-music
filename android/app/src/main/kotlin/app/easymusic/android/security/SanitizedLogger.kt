package app.easymusic.android.security

import android.util.Log

enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

interface LogSink {
    fun log(level: LogLevel, tag: String, message: String)
}

object AndroidLogSink : LogSink {
    override fun log(level: LogLevel, tag: String, message: String) {
        when (level) {
            LogLevel.DEBUG -> Log.d(tag, message)
            LogLevel.INFO -> Log.i(tag, message)
            LogLevel.WARN -> Log.w(tag, message)
            LogLevel.ERROR -> Log.e(tag, message)
        }
    }
}

/**
 * 统一严格白名单日志包装器：
 * - 仅允许结构化受限字段（event、partitionTag、httpStatus、errorCode、requestId），移除自由文本 note 参数；
 * - errorCode 强制命中封闭白名单，未命中一律降级为 unknown_error_code；
 * - requestId 严格校验 ^[A-Za-z0-9_-]{1,64}$，越界整值降级为 invalid_request_id（绝不截断拼接）。
 */
class SanitizedLogger(
    private val sink: LogSink = AndroidLogSink,
    private val defaultTag: String = "EasyMusic",
) {
    fun info(
        event: String,
        partitionTag: String? = null,
        httpStatus: Int? = null,
        requestId: String? = null,
        errorCode: String? = null,
    ) = emit(LogLevel.INFO, event, partitionTag, httpStatus, requestId, errorCode)

    fun warn(
        event: String,
        partitionTag: String? = null,
        httpStatus: Int? = null,
        requestId: String? = null,
        errorCode: String? = null,
    ) = emit(LogLevel.WARN, event, partitionTag, httpStatus, requestId, errorCode)

    fun error(
        event: String,
        partitionTag: String? = null,
        httpStatus: Int? = null,
        requestId: String? = null,
        errorCode: String? = null,
    ) = emit(LogLevel.ERROR, event, partitionTag, httpStatus, requestId, errorCode)

    private fun emit(
        level: LogLevel,
        event: String,
        partitionTag: String?,
        httpStatus: Int?,
        requestId: String?,
        errorCode: String?,
    ) {
        val parts = ArrayList<String>(5)
        parts.add("event=${sanitizeEvent(event)}")
        if (!partitionTag.isNullOrBlank()) {
            parts.add("partition=${sanitizePartitionTag(partitionTag)}")
        }
        if (httpStatus != null && httpStatus in 100..599) {
            parts.add("status=$httpStatus")
        }
        if (!errorCode.isNullOrBlank()) {
            parts.add("code=${sanitizeErrorCode(errorCode)}")
        }
        if (!requestId.isNullOrBlank()) {
            parts.add("requestId=${sanitizeRequestIdForLog(requestId)}")
        }
        sink.log(level, defaultTag, parts.joinToString(" "))
    }

    companion object {
        const val UNKNOWN_ERROR_CODE = "unknown_error_code"
        const val INVALID_REQUEST_ID = "invalid_request_id"
        const val INVALID_EVENT = "invalid_event"
        const val INVALID_PARTITION = "invalid_partition"

        private val EVENT_PATTERN = Regex("^[a-z0-9]+(?:[._-][a-z0-9]+){0,7}$")
        private val PARTITION_TAG_PATTERN = Regex("^[0-9a-f]{8}(?:/[0-9a-f]{8})?$")
        private val REQUEST_ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,64}$")

        /**
         * 封闭错误码白名单：严格覆盖服务端公开契约业务码与客户端固定诊断码，禁止未知文本直记。
         */
        val ALLOWED_ERROR_CODES: Set<String> = setOf(
            // 平台通用
            "not_ready",
            "not_found",
            "method_not_allowed",
            "invalid_request",
            "invalid_query",
            "validation_error",
            "service_unavailable",
            // 认证与会话
            "invalid_credentials",
            "unauthorized",
            "session_expired",
            "token_expired",
            "session_revoked",
            "account_disabled",
            "member_disabled",
            "forbidden",
            "csrf_rejected",
            "rate_limited",
            "already_initialized",
            "invalid_bootstrap_token",
            // 曲库与检索
            "stale_cursor",
            "search_timeout",
            "search_rebuild_busy",
            "catalog_storage",
            "catalog_not_found",
            "catalog_conflict",
            "no_available_copy",
            "invalid_source",
            "stale_empty_confirmation",
            // 音频与转码
            "unknown_track",
            "track_missing",
            "track_delisted",
            "track_unavailable",
            "invalid_quality",
            "transcode_disabled",
            "transcode_busy",
            "transcode_failed",
            "transcode_cache_unavailable",
            "audio_unavailable",
            "invalid_range",
            "precondition_failed",
            // 个人资产与播放历史
            "favorite_storage",
            "playlist_not_found",
            "playlist_version_conflict",
            "playlist_track_unavailable",
            "playlist_owned",
            "playlist_storage",
            "event_conflict",
            "history_storage",
            // 客户端本地诊断码
            "cleartext_unconfirmed",
            "cleartext_public_blocked",
            "redirect_blocked",
            "cert_error",
            "network_unreachable",
            "invalid_response_schema",
            "invalid_audio_range",
            "download_quality_mismatch",
            "audio_too_large",
            "invalid_cover",
            "invalid_event_response",
            "asset_request_failed",
            "session_state_changed",
            // Media3 播放错误归类码
            "media3_io_error",
            "media3_parsing_error",
            "media3_decoding_error",
            "media3_audio_track_error",
            "media3_remote_error",
            "media3_playback_error",
        )

        private val JWT_PATTERN = Regex("\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\b")
        private val BEARER_PATTERN = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
        private val COOKIE_HEADER_PATTERN = Regex("(?i)(set-cookie|cookie)\\s*:\\s*[^\\r\\n]+")
        private val QUOTED_SECRET_PATTERN = Regex(
            "(?i)(access[_-]?token|refresh[_-]?token|current[_-]?password|new[_-]?password|password|authorization|x-csrf-token|csrf[_-]?token|session[_-]?id|secret)(\"?\\s*[=:]\\s*)(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')"
        )
        private val UNQUOTED_SECRET_PATTERN = Regex(
            "(?i)(access[_-]?token|refresh[_-]?token|current[_-]?password|new[_-]?password|password|authorization|cookie|set-cookie|x-csrf-token|csrf[_-]?token|session[_-]?id|secret)(\\s*[=:]\\s*)([^\\s\"',;&}]+)"
        )

        fun sanitizeRequestIdOrNull(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            return if (REQUEST_ID_PATTERN.matches(trimmed)) trimmed else null
        }

        fun sanitizeRequestIdForLog(raw: String): String =
            sanitizeRequestIdOrNull(raw) ?: INVALID_REQUEST_ID

        fun sanitizeErrorCode(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed in ALLOWED_ERROR_CODES) trimmed else UNKNOWN_ERROR_CODE
        }

        private fun sanitizeEvent(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.length <= 64 && EVENT_PATTERN.matches(trimmed)) trimmed else INVALID_EVENT
        }

        private fun sanitizePartitionTag(raw: String): String {
            val trimmed = raw.trim()
            return if (PARTITION_TAG_PATTERN.matches(trimmed)) trimmed else INVALID_PARTITION
        }

        fun redactSensitive(raw: String): String {
            val noJwt = JWT_PATTERN.replace(raw, "[REDACTED_JWT]")
            val noBearer = BEARER_PATTERN.replace(noJwt, "Bearer [REDACTED]")
            val noCookies = COOKIE_HEADER_PATTERN.replace(noBearer) { match ->
                "${match.groupValues[1]}: [REDACTED]"
            }
            val noQuoted = QUOTED_SECRET_PATTERN.replace(noCookies) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}\"[REDACTED]\""
            }
            return UNQUOTED_SECRET_PATTERN.replace(noQuoted) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
            }
        }
    }
}
