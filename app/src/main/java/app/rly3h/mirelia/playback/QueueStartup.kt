package app.rly3h.mirelia.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * How one service instance brings the saved queue back. The saved queue is loaded and put into
 * the player, paused, unless a controller started something first; a media button press on an
 * empty player asks for the queue through [resume]; and [snapshotToSave] says when the player's
 * queue may be written. Everything runs on the main thread.
 */
@OptIn(UnstableApi::class)
class QueueStartup(private val persistence: QueuePersistence, private val resolver: TrackResolver) {
    // Set when a controller sets or adds items, or changes shuffle or repeat, before the saved
    // queue is in place. That queue and its modes must then not replace what the user chose.
    private var controllerTouchedQueue = false

    // The saved queue is in the player, or has been given up on. Until then the player is empty
    // only because nothing was restored yet, and saving it would clear the saved queue.
    private var settled = false
    private val settledSignal = CompletableDeferred<Unit>()

    // The player has held items in this instance. A failed or empty restore leaves it empty,
    // and that must not clear the queue that is still saved.
    private var hadItems = false

    /** A controller is about to set or add items. */
    fun onControllerQueueRequest() {
        if (!settled) controllerTouchedQueue = true
    }

    /** Feed this the player's events. */
    fun onEvents(player: Player, events: Player.Events) {
        if (player.mediaItemCount > 0) hadItems = true
        if (!settled && events.containsAny(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)) {
            controllerTouchedQueue = true
        }
    }

    /**
     * Loads the saved queue and puts it into [player], with its modes. A player that already
     * has items, or a controller that has set items or modes meanwhile, keeps what it has.
     * Returns true in that case, because that queue has not been saved yet.
     */
    suspend fun restoreInto(player: Player): Boolean {
        val restored = try {
            persistence.restore(resolver)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Reading the saved queue failed", e)
            null
        }
        val userStarted = controllerTouchedQueue || player.mediaItemCount > 0
        if (restored != null && !userStarted) {
            applyModes(player, restored)
            player.setMediaItems(restored.items.mediaItems, restored.items.startIndex, restored.items.startPositionMs)
            hadItems = true
        }
        settled = true
        settledSignal.complete(Unit)
        return userStarted
    }

    /**
     * The items for a play request on an empty player, as when a media button starts the
     * service after process death. When the start-up load has already filled the player, those
     * items are returned, so they are not put in a second time. Otherwise the queue is read
     * again, to get what was saved last; the modes are applied only for a request that plays.
     */
    suspend fun resume(player: Player, isForPlayback: Boolean): MediaSession.MediaItemsWithStartPosition {
        settledSignal.await()
        if (player.mediaItemCount > 0) {
            return MediaSession.MediaItemsWithStartPosition(
                List(player.mediaItemCount) { player.getMediaItemAt(it) },
                player.currentMediaItemIndex,
                player.currentPosition,
            )
        }
        val restored = checkNotNull(persistence.restore(resolver)) { "No saved queue to resume" }
        if (isForPlayback) applyModes(player, restored)
        return restored.items
    }

    /** The queue to save, or null when it must not be saved now. */
    fun snapshotToSave(player: Player): QueueSnapshot? {
        if (!settled) return null
        if (player.mediaItemCount > 0) hadItems = true else if (!hadItems) return null
        return QueueSnapshot(
            paths = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId },
            index = player.currentMediaItemIndex,
            // An ended queue would resume at its last millisecond, which ends it again at once.
            positionMs = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition,
            shuffle = player.shuffleModeEnabled,
            repeat = when (player.repeatMode) {
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                else -> RepeatMode.OFF
            },
        )
    }

    // The restored items carry neither mode, so they are set on the player beside them.
    private fun applyModes(player: Player, restored: RestoredQueue) {
        player.shuffleModeEnabled = restored.shuffle
        player.repeatMode = when (restored.repeat) {
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        }
    }

    private companion object {
        const val TAG = "MireliaQueue"
    }
}
