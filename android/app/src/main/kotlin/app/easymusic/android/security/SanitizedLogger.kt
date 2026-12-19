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
 * 统一脱敏日志包装器：仅输出白名单诊断字段，强制剔除/掩码所有令牌、密码与 Cookie 片段。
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
        note: String? = null,
    ) = emit(LogLevel.INFO, event, partitionTag, httpStatus, requestId, errorCode, note)

    fun warn(
        event: String,
        partitionTag: String? = null,
        httpStatus: Int? = null,
        requestId: String? = null,
        errorCode: String? = null,
        note: String? = null,
    ) = emit(LogLevel.WARN, event, partitionTag, httpStatus, requestId, errorCode, note)

    fun error(
        event: String,
        partitionTag: String? = null,
        httpStatus: Int? = null,
        requestId: String? = null,
        errorCode: String? = null,
        note: String? = null,
    ) = emit(LogLevel.ERROR, event, partitionTag, httpStatus, requestId, errorCode, note)

    private fun emit(
        level: LogLevel,
        event: String,
        partitionTag: String?,
        httpStatus: Int?,
        requestId: String?,
        errorCode: String?,
        note: String?,
    ) {
        val parts = ArrayList<String>(6)
        parts.add("event=${sanitizeToken(event)}")
        if (!partitionTag.isNullOrBlank()) {
            parts.add("partition=${sanitizeToken(partitionTag)}")
        }
        if (httpStatus != null) {
            parts.add("status=$httpStatus")
        }
        if (!errorCode.isNullOrBlank()) {
            parts.add("code=${sanitizeToken(errorCode)}")
        }
        if (!requestId.isNullOrBlank()) {
            parts.add("requestId=${sanitizeToken(requestId)}")
        }
        if (!note.isNullOrBlank()) {
            parts.add("note=${redactSensitive(note)}")
        }
        sink.log(level, defaultTag, parts.joinToString(" "))
    }

    companion object {
        private val BEARER_PATTERN = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
        private val COOKIE_HEADER_PATTERN = Regex("(?i)(set-cookie|cookie)\\s*:\\s*[^\\r\\n]+")
        private val QUOTED_SECRET_PATTERN = Regex(
            "(?i)(access[_-]?token|refresh[_-]?token|current[_-]?password|new[_-]?password|password|authorization|csrf[_-]?token)(\"?\\s*[=:]\\s*)(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')"
        )
        private val UNQUOTED_SECRET_PATTERN = Regex(
            "(?i)(access[_-]?token|refresh[_-]?token|current[_-]?password|new[_-]?password|password|authorization|cookie|set-cookie|csrf[_-]?token)(\\s*[=:]\\s*)([^\\s\"',;&}]+)"
        )

        fun redactSensitive(raw: String): String {
            val noBearer = BEARER_PATTERN.replace(raw, "Bearer [REDACTED]")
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

        private fun sanitizeToken(raw: String): String =
            redactSensitive(raw).replace('\n', ' ').replace('\r', ' ').trim()
    }
}
