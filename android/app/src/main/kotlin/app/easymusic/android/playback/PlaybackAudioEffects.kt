package app.easymusic.android.playback

import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

enum class AudioEffectPreset(
    val label: String,
    val description: String,
) {
    OFF("关闭", "原始音频输出，不施加均衡处理"),
    VOCAL("人声增强", "适度提升 1 kHz – 4 kHz 人声频段"),
    BASS("低音增强", "强化 250 Hz 以下低频响应"),
    BRIGHT("清亮通透", "提升 4 kHz 以上高频泛音"),
}

data class AudioEffectState(
    val preset: AudioEffectPreset = AudioEffectPreset.OFF,
    val attachedSessionId: Int = 0,
    val supported: Boolean = true,
    val active: Boolean = false,
    val statusNote: String = "关闭状态（原声输出）",
)

/**
 * 绑定到 ExoPlayer 真实 audioSessionId 的 Android 原生 Equalizer 音效控制器。
 * 不改动 Media3 音频管线，所有 Equalizer 调用都在播放器主线程串行执行，设备不支持时诚实回退关闭状态。
 */
@OptIn(UnstableApi::class)
class PlaybackAudioEffects(
    private val player: ExoPlayer,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    private val listeners = CopyOnWriteArrayList<(AudioEffectState) -> Unit>()
    private var equalizer: Equalizer? = null
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var selectedPreset: AudioEffectPreset = AudioEffectPreset.OFF
    private var released = false

    @Volatile
    private var state: AudioEffectState = AudioEffectState()

    private val sessionListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            applyOnMainThread(selectedPreset, audioSessionId)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && selectedPreset != AudioEffectPreset.OFF) {
                applyOnMainThread(selectedPreset, player.audioSessionId)
            }
        }
    }

    init {
        handler.post {
            if (!released) {
                player.addListener(sessionListener)
                val sessionId = player.audioSessionId
                if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId != 0) {
                    attachedSessionId = sessionId
                }
            }
        }
    }

    fun currentState(): AudioEffectState = state

    fun addListener(listener: (AudioEffectState) -> Unit) {
        listeners.addIfAbsent(listener)
        listener(state)
    }

    fun removeListener(listener: (AudioEffectState) -> Unit) {
        listeners.remove(listener)
    }

    fun selectPreset(preset: AudioEffectPreset) {
        handler.post {
            if (released) return@post
            selectedPreset = preset
            applyOnMainThread(preset, player.audioSessionId)
        }
    }

    fun release() {
        handler.post {
            if (released) return@post
            released = true
            player.removeListener(sessionListener)
            releaseEqualizerLocked()
            listeners.clear()
        }
    }

    private fun applyOnMainThread(preset: AudioEffectPreset, sessionId: Int) {
        if (released) return
        if (preset == AudioEffectPreset.OFF) {
            runCatching { equalizer?.enabled = false }
            publishState(
                AudioEffectState(
                    preset = AudioEffectPreset.OFF,
                    attachedSessionId = if (sessionId > 0) sessionId else 0,
                    supported = state.supported,
                    active = false,
                    statusNote = "关闭状态（原声输出）",
                ),
            )
            return
        }

        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) {
            publishState(
                AudioEffectState(
                    preset = preset,
                    attachedSessionId = 0,
                    supported = true,
                    active = false,
                    statusNote = "已选择「${preset.label}」，将在播放启动后自动绑定播放会话",
                ),
            )
            return
        }

        val eq = ensureEqualizer(sessionId)
        if (eq == null) {
            selectedPreset = AudioEffectPreset.OFF
            publishState(
                AudioEffectState(
                    preset = AudioEffectPreset.OFF,
                    attachedSessionId = 0,
                    supported = false,
                    active = false,
                    statusNote = "当前设备不支持原生均衡器，已保持原声输出",
                ),
            )
            return
        }

        val applied = runCatching {
            val bandCount = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            val minLevel = range[0].toInt()
            val maxLevel = range[1].toInt()
            for (bandIndex in 0 until bandCount) {
                val band = bandIndex.toShort()
                val centerHz = eq.getCenterFreq(band) / 1000 // milliHz -> Hz
                val gainRatio = gainRatioFor(preset, centerHz)
                val targetLevel = when {
                    gainRatio >= 0f -> (maxLevel * gainRatio).roundToInt()
                    else -> (-minLevel * gainRatio).roundToInt()
                }.coerceIn(minLevel, maxLevel).toShort()
                eq.setBandLevel(band, targetLevel)
            }
            eq.enabled = true
            eq.enabled
        }.getOrDefault(false)

        if (applied) {
            publishState(
                AudioEffectState(
                    preset = preset,
                    attachedSessionId = sessionId,
                    supported = true,
                    active = true,
                    statusNote = "已通过系统均衡器作用于当前播放会话（Session #$sessionId）",
                ),
            )
        } else {
            selectedPreset = AudioEffectPreset.OFF
            releaseEqualizerLocked()
            publishState(
                AudioEffectState(
                    preset = AudioEffectPreset.OFF,
                    attachedSessionId = 0,
                    supported = false,
                    active = false,
                    statusNote = "当前设备均衡器未能启用，已回退原声输出",
                ),
            )
        }
    }

    private fun ensureEqualizer(sessionId: Int): Equalizer? {
        if (equalizer != null && attachedSessionId == sessionId) {
            return equalizer
        }
        releaseEqualizerLocked()
        return runCatching {
            Equalizer(0, sessionId).also { created ->
                equalizer = created
                attachedSessionId = sessionId
            }
        }.getOrNull()
    }

    private fun releaseEqualizerLocked() {
        runCatching { equalizer?.release() }
        equalizer = null
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    private fun gainRatioFor(preset: AudioEffectPreset, centerHz: Int): Float = when (preset) {
        AudioEffectPreset.OFF -> 0f
        AudioEffectPreset.VOCAL -> when {
            centerHz < 200 -> -0.15f
            centerHz in 200..700 -> 0.10f
            centerHz in 701..4200 -> 0.42f
            else -> 0.15f
        }
        AudioEffectPreset.BASS -> when {
            centerHz <= 120 -> 0.48f
            centerHz in 121..300 -> 0.34f
            centerHz in 301..1000 -> 0.05f
            else -> -0.05f
        }
        AudioEffectPreset.BRIGHT -> when {
            centerHz <= 200 -> 0.0f
            centerHz in 201..1500 -> 0.08f
            centerHz in 1501..5000 -> 0.28f
            else -> 0.45f
        }
    }

    private fun publishState(next: AudioEffectState) {
        state = next
        listeners.forEach { listener -> runCatching { listener(next) } }
    }
}
