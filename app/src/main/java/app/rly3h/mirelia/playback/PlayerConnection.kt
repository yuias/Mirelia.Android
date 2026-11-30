package app.rly3h.mirelia.playback

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the UI shows of the player. It is rebuilt only from player callbacks. [positionMs] was
 * read at [positionAtElapsedMs] (`SystemClock.elapsedRealtime`); while [isPlaying], use
 * [positionAt] to get the position at a later time.
 */
data class PlayerUiState(
    val hasMedia: Boolean = false,
    val title: String = "",
    val artist: String = "",
    /** The current item's media id, which is the file path; artwork is loaded from it. */
    val mediaId: String? = null,
    val isPlaying: Boolean = false,
    val showPause: Boolean = false,
    val canNext: Boolean = false,
    val canSeek: Boolean = false,
    val durationMs: Long = C.TIME_UNSET,
    val positionMs: Long = 0,
    val positionAtElapsedMs: Long = 0,
) {
    fun positionAt(nowElapsedMs: Long): Long {
        val position = if (isPlaying) positionMs + (nowElapsedMs - positionAtElapsedMs).coerceAtLeast(0) else positionMs
        return if (durationMs > 0) position.coerceAtMost(durationMs) else position
    }
}

/**
 * UI-side handle on the playback service's player. It connects in [connect] and releases in
 * [release], so nothing is held while the UI is hidden. All calls are made on the main thread.
 */
@OptIn(UnstableApi::class)
class PlayerConnection(private val context: Context) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish(player)
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            // The service went away; a later connect() starts over. A controller this
            // connection no longer holds must not release the current one.
            if (controller !== this@PlayerConnection.controller) return
            release()
        }
    }

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val pending = MediaController.Builder(context, token).setListener(controllerListener).buildAsync()
        future = pending
        pending.addListener({
            // release() may have run while the connection was being made.
            if (future !== pending) return@addListener
            val connected = try {
                pending.get()
            } catch (_: ExecutionException) {
                future = null
                return@addListener
            }
            controller = connected
            connected.addListener(playerListener)
            publish(connected)
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        val pending = future ?: return
        future = null
        controller = null
        MediaController.releaseFuture(pending)
        _state.value = PlayerUiState()
    }

    /**
     * Replaces the queue with [paths] (absolute file paths; the service validates them) and plays
     * [index]. Shuffle mode is set to [shuffle] first, so the new queue is ordered under it with
     * [index] first.
     */
    fun playPaths(paths: List<String>, index: Int, shuffle: Boolean = false) {
        val player = controller ?: return
        player.shuffleModeEnabled = shuffle
        player.setMediaItems(paths.map { MediaItem.Builder().setMediaId(it).build() }, index, C.TIME_UNSET)
        player.prepare()
        player.play()
    }

    fun togglePlay() {
        // Also handles buffering (pause) and a finished queue (restart), where isPlaying is false.
        Util.handlePlayPauseButtonAction(controller ?: return)
    }

    fun next() {
        controller?.seekToNext()
    }

    fun seekTo(positionMs: Long) {
        val player = controller ?: return
        player.seekTo(positionMs)
        // The seek is reflected locally at once; publish so the slider does not jump back.
        publish(player)
    }

    private fun publish(player: Player) {
        val item = player.currentMediaItem
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            ?: item?.mediaMetadata?.durationMs
            ?: C.TIME_UNSET
        _state.value = PlayerUiState(
            hasMedia = item != null,
            title = item?.mediaMetadata?.title?.toString().orEmpty(),
            artist = item?.mediaMetadata?.artist?.toString().orEmpty(),
            mediaId = item?.mediaId,
            isPlaying = player.isPlaying,
            showPause = !Util.shouldShowPlayButton(player),
            canNext = player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT),
            canSeek = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
            durationMs = duration,
            positionMs = player.currentPosition,
            positionAtElapsedMs = SystemClock.elapsedRealtime(),
        )
    }
}
