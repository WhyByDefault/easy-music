package app.easymusic.android.playback

import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.SimpleJson
import app.easymusic.android.security.writeAtomicBytes
import java.io.File
import java.util.Locale

/**
 * EasyMusic 公开音频档位（原音优先，按服务能力提供 AAC 256 / 128 / 64 kbps）。
 * budgetRank 越大代表带宽/流量消耗越高。
 */
enum class AudioQuality(
    val wireValue: String,
    val label: String,
    val shortLabel: String,
    val budgetRank: Int,
) {
    AAC_64("aac_64", "AAC 64 kbps", "AAC 64k", 1),
    AAC_128("aac_128", "AAC 128 kbps", "AAC 128k", 2),
    AAC_256("aac_256", "AAC 256 kbps", "AAC 256k", 3),
    ORIGINAL("original", "原音", "原音", 4),
    ;

    /**
     * 判断当前候选档位是否超出用户请求的流量预算。
     */
    fun exceedsBudgetOf(requested: AudioQuality): Boolean = this.budgetRank > requested.budgetRank

    companion object {
        val DISPLAY_ORDER: List<AudioQuality> = listOf(ORIGINAL, AAC_256, AAC_128, AAC_64)

        fun fromWire(raw: String?): AudioQuality? {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
            return entries.firstOrNull { it.wireValue == normalized }
        }
    }
}

enum class NetworkRoute(val label: String) {
    WIFI("Wi-Fi"),
    CELLULAR("蜂窝网络"),
}

/**
 * 每台设备独立保存的三种网络或下载音质偏好。
 */
data class QualityPreferences(
    val wifi: AudioQuality = AudioQuality.ORIGINAL,
    val cellular: AudioQuality = AudioQuality.AAC_128,
    val download: AudioQuality = AudioQuality.ORIGINAL,
) {
    fun preferredFor(route: NetworkRoute): AudioQuality = when (route) {
        NetworkRoute.WIFI -> wifi
        NetworkRoute.CELLULAR -> cellular
    }
}

/**
 * 设备本地音质偏好存储（原子写入 quality_preferences.json，不跨设备同步）。
 */
class QualityPreferenceStore(
    private val rootDir: File,
    private val logger: SanitizedLogger = SanitizedLogger(),
) {
    private val ioLock = Any()

    private fun prefFile(): File = File(rootDir, "quality_preferences.json")

    fun load(): QualityPreferences = synchronized(ioLock) {
        val file = prefFile()
        if (!file.isFile) return QualityPreferences()
        try {
            val obj = SimpleJson.parseObject(file.readText(Charsets.UTF_8))
            QualityPreferences(
                wifi = AudioQuality.fromWire(obj["wifi"] as? String) ?: AudioQuality.ORIGINAL,
                cellular = AudioQuality.fromWire(obj["cellular"] as? String) ?: AudioQuality.AAC_128,
                download = AudioQuality.fromWire(obj["download"] as? String) ?: AudioQuality.ORIGINAL,
            )
        } catch (_: Exception) {
            logger.warn(event = "playback.quality_prefs_load_failed")
            QualityPreferences()
        }
    }

    fun save(prefs: QualityPreferences) = synchronized(ioLock) {
        val payload = linkedMapOf<String, Any?>(
            "wifi" to prefs.wifi.wireValue,
            "cellular" to prefs.cellular.wireValue,
            "download" to prefs.download.wireValue,
        )
        writeAtomicBytes(prefFile(), SimpleJson.encode(payload).toByteArray(Charsets.UTF_8))
    }
}

fun formatMediaBytes(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    val kb = 1024.0
    val mb = kb * 1024.0
    return when {
        bytes >= mb -> String.format(Locale.US, "%.2f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatAudioMimeLabel(mime: String?): String = when (mime?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim()) {
    "audio/flac", "audio/x-flac" -> "FLAC"
    "audio/mpeg", "audio/mp3" -> "MP3"
    "audio/mp4", "audio/aac", "audio/x-m4a" -> "M4A / AAC"
    "audio/wav", "audio/x-wav", "audio/wave" -> "WAV"
    "audio/ogg" -> "OGG"
    else -> mime?.substringAfter('/')?.uppercase(Locale.ROOT)?.ifBlank { "音频" } ?: "音频"
}
