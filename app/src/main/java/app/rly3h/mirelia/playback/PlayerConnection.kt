package app.rly3h.mirelia.playback

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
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
 * One entry of the play queue. [index] is its position in the player's playlist, which the
 * queue edits take; it differs from the position in [PlayerUiState.queue] under shuffle. [id]
 * is unique among the entries, also when the same file is queued twice, and is kept when the
 * playlist is reordered. When one of two copies of a file is removed, the later copy takes the
 * earlier copy's id.
 */
data class QueueItem(
    val index: Int,
    val id: String,
    val title: String,
    val artist: String,
    /** The file the artwork is read from; null shows the placeholder. */
    val artworkPath: String?,
)

/**
 * What the UI shows of the player. It is rebuilt only from player callbacks. [positionMs] was
 * read at [positionAtElapsedMs] (`SystemClock.elapsedRealtime`); while [isPlaying], use
 * `ui.player.PositionExtrapolator` to get the position at a later time.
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
    val shuffle: Boolean = false,
    /** A `Player.REPEAT_MODE_*` constant. */
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    /** The playlist index of the current item. */
    val currentIndex: Int = C.INDEX_UNSET,
    /** The whole queue in play order: the shuffle order while shuffle is on. */
    val queue: List<QueueItem> = emptyList(),
)

/** The repeat mode after [mode] when the repeat button is pressed: off, all, one, off. */
fun nextRepeatMode(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
    else -> Player.REPEAT_MODE_OFF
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
        override fun onEvents(player: Player, events: Player.Events) = publish(
            player,
            rebuildQueue = events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED),
        )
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

    fun previous() {
        controller?.seekToPrevious()
    }

    fun setShuffle(enabled: Boolean) {
        controller?.shuffleModeEnabled = enabled
    }

    fun cycleRepeat() {
        val player = controller ?: return
        player.repeatMode = nextRepeatMode(player.repeatMode)
    }

    fun seekTo(positionMs: Long) {
        val player = controller ?: return
        player.seekTo(positionMs)
        // The seek is reflected locally at once; publish so the slider does not jump back.
        publish(player, rebuildQueue = false)
    }

    fun jumpTo(index: Int) {
        controller?.seekToDefaultPosition(index)
    }

    fun moveQueueItem(from: Int, to: Int) {
        controller?.moveMediaItem(from, to)
    }

    fun removeQueueItem(index: Int) {
        controller?.removeMediaItem(index)
    }

    /** [rebuildQueue] is false when the playlist and the shuffle mode cannot have changed. */
    private fun publish(player: Player, rebuildQueue: Boolean = true) {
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
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            currentIndex = player.currentMediaItemIndex.takeIf { item != null } ?: C.INDEX_UNSET,
            // The queue can hold a whole library, so it is read again only when it can have changed.
            queue = if (rebuildQueue) queueItemsOf(player.currentTimeline, player.shuffleModeEnabled) else _state.value.queue,
        )
    }
}

/**
 * The entries of [timeline] in play order: the order Media3 walks with [shuffle] on, else the
 * playlist order. A [Timeline] that crossed a `MediaController` still carries the order.
 */
internal fun queueItemsOf(timeline: Timeline, shuffle: Boolean): List<QueueItem> {
    val order = ArrayList<Int>(timeline.windowCount)
    var index = timeline.getFirstWindowIndex(shuffle)
    while (index != C.INDEX_UNSET && order.size < timeline.windowCount) {
        order += index
        index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
    }
    val window = Timeline.Window()
    val items = Array(timeline.windowCount) { timeline.getWindow(it, window).mediaItem }
    // The same file can be queued twice, so the id adds a count of the earlier copies in the
    // playlist; it does not depend on the play order.
    val copies = HashMap<String, Int>()
    val ids = Array(items.size) { i -> items[i].mediaId.let { it + "#" + copies.merge(it, 1, Int::plus)!! } }
    return order.map { i ->
        val item = items[i]
        QueueItem(
            index = i,
            id = ids[i],
            title = item.mediaMetadata.title?.toString().orEmpty().ifEmpty { item.mediaId.substringAfterLast('/') },
            artist = item.mediaMetadata.artist?.toString().orEmpty(),
            artworkPath = item.mediaId,
        )
    }
}
