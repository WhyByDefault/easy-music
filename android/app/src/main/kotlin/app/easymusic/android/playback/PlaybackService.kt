package app.easymusic.android.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommands
import app.easymusic.android.EasyMusicApplication
import app.easymusic.android.MainActivity
import app.easymusic.android.partition.PartitionKey

/** 系统控件与应用内操作都交给同一个播放控制器处理。 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var session: MediaSession
    private lateinit var controller: PlaybackController
    private lateinit var currentEpoch: () -> Long
    private val mainHandler = Handler(Looper.getMainLooper())
    private var foregroundPartition: PartitionKey? = null
    private var foregroundEpoch: Long? = null
    private var preservingForeground = false
    private val stateListener: (PlaybackState) -> Unit = {
        mainHandler.post {
            if (preservingForeground && !isPreparingInForegroundPartition()) {
                val player = session.player
                val needsForeground = player.playWhenReady &&
                    player.playbackState in setOf(Player.STATE_READY, Player.STATE_BUFFERING)
                onUpdateNotification(session, needsForeground)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as EasyMusicApplication
        controller = app.playbackController
        currentEpoch = app.sessionCoordinator::currentEpoch
        val player = SessionPlayer(app.playbackEngine.player, controller, ::preparingSequence)
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    if (controller.uid != applicationInfo.uid &&
                        !controller.isTrusted && !session.isMediaNotificationController(controller)
                    ) {
                        return MediaSession.ConnectionResult.reject()
                    }
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(SessionCommands.EMPTY)
                        .setAvailablePlayerCommands(SYSTEM_COMMANDS)
                        .build()
                }
            })
            .build()
        addSession(session)
        controller.addStateListener(stateListener)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        // Android 15 在后台切歌的探测间隙也需要前台身份，才能为下一首取得音频焦点。
        // 仅允许同一分区内已开始的连续播放保留前台身份。
        if (!startInForegroundRequired && isPreparingInForegroundPartition()) {
            preservingForeground = true
            return
        }
        preservingForeground = false
        foregroundPartition = if (startInForegroundRequired) controller.currentState().partitionKey else null
        foregroundEpoch = if (startInForegroundRequired) currentEpoch() else null
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    private fun preparingSequence(): Long? {
        val current = controller.currentState()
        return current.playbackSeq.takeIf {
            foregroundPartition != null && foregroundPartition == current.partitionKey &&
                foregroundEpoch == currentEpoch() && current.status == PlaybackStatus.LOADING
        }
    }

    private fun isPreparingInForegroundPartition(): Boolean {
        val current = controller.currentState()
        return preparingSequence() == current.playbackSeq && current.playWhenReady
    }

    override fun onDestroy() {
        controller.removeStateListener(stateListener)
        mainHandler.removeCallbacksAndMessages(null)
        removeSession(session)
        session.release()
        super.onDestroy()
    }

    private companion object {
        val SYSTEM_COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
            ).build()
    }
}

@OptIn(UnstableApi::class)
private class SessionPlayer(
    private val enginePlayer: Player,
    private val controller: PlaybackController,
    private val preparingSequence: () -> Long?,
) : ForwardingPlayer(enginePlayer) {
    override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
        .addAll(
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        ).build()

    override fun isCommandAvailable(command: Int): Boolean = command in availableCommands

    private fun currentSequence(): Long? = preparingSequence()
        ?: enginePlayer.currentMediaItem?.mediaId?.toLongOrNull()

    override fun play() {
        currentSequence()?.let { controller.resume(expectedSeq = it) }
    }

    override fun pause() {
        currentSequence()?.let { controller.pause(expectedSeq = it) }
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) play() else pause()
    }

    override fun seekTo(positionMs: Long) {
        currentSequence()?.let { controller.seekTo(positionMs, expectedSeq = it) }
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (mediaItemIndex == currentMediaItemIndex) seekTo(positionMs)
    }

    override fun seekToNext() {
        currentSequence()?.let { controller.skipNext(expectedSeq = it) }
    }

    override fun seekToNextMediaItem() = seekToNext()

    override fun seekToPrevious() {
        currentSequence()?.let { controller.skipPrevious(expectedSeq = it) }
    }

    override fun seekToPreviousMediaItem() = seekToPrevious()

    override fun stop() {
        currentSequence()?.let { controller.stop(expectedSeq = it) }
    }
}
