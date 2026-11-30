package app.rly3h.mirelia.playback

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.rly3h.mirelia.MainActivity
import app.rly3h.mirelia.MireliaApplication
import app.rly3h.mirelia.R
import app.rly3h.mirelia.engine.AndroidAudioRouteSource
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.HandlerThreadScheduler
import app.rly3h.mirelia.engine.NativeEngineApi
import app.rly3h.mirelia.engine.OutputRouteController
import app.rly3h.mirelia.engine.OutputStatus
import app.rly3h.mirelia.engine.TrackFormatSource
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/**
 * Hosts the [EnginePlayer] and its [MediaSession] so playback outlives the UI. Media3 starts
 * the service in the foreground (type `mediaPlayback`, declared in the manifest) while
 * playback is ongoing and shows its default media notification.
 *
 * The play queue is saved through [QueuePersistence] when it changes, when playback pauses or
 * stops, and when the task is removed or the service is destroyed; saves are debounced and
 * never run on a timer while playing. The saved queue is loaded when the service starts and
 * put into the still empty player, paused. A media button press that reaches a service with an
 * empty player (after process death, with the first load still running) asks for the same
 * queue through [MediaSession.Callback.onPlaybackResumption].
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val scheduler = HandlerThreadScheduler()
    private var engine: AudioEngine? = null
    private var session: MediaSession? = null
    private var becomingNoisy: BecomingNoisyHandler? = null
    private var routeSource: AndroidAudioRouteSource? = null

    // Snapshots wait here for a single consumer (started in onCreate), so writes happen in order
    // and a slow one cannot land after a newer one. Closed in onDestroy, which ends the consumer.
    private val queueSaves = Channel<QueueSnapshot>(Channel.CONFLATED)
    private var saveJob: Job? = null
    private lateinit var restoredQueue: Deferred<RestoredQueue?>

    // Set once the saved queue has been loaded and put into the player. Until then the player is
    // empty only because nothing was restored yet, and saving it would clear the saved queue.
    private var queueRestoreSettled = false

    // Main thread only. A status posted before the engine's release can still arrive after
    // onDestroy, and must not overwrite the NONE written there.
    private var destroyed = false

    override fun onCreate() {
        super.onCreate()
        val graph = (application as MireliaApplication).graph
        val outputStatus = graph.outputStatus
        val notificationArtwork = NotificationArtwork(graph.artworkSource)
        val routes = AndroidAudioRouteSource(getSystemService(AudioManager::class.java))
        routeSource = routes
        val player = EnginePlayer(
            engineFactory = { listener ->
                // The player keeps the output path for the focus policy; the status also goes
                // to the UI and the log, which the player has no use for.
                val observed = object : AudioEngine.Listener by listener {
                    override fun onOutput(status: OutputStatus) {
                        listener.onOutput(status)
                        if (destroyed) return
                        outputStatus.value = status
                        Log.i(OUTPUT_TAG, "${status.path} plan=${status.plan} readback=${status.info}")
                    }
                }
                // The clock is shared with the player, which extrapolates positions from it.
                AudioEngine(
                    NativeEngineApi(),
                    scheduler,
                    SystemClock::elapsedRealtime,
                    mainExecutor,
                    observed,
                    OutputRouteController(routes, TrackFormatSource.Native),
                ).also { engine = it }
            },
            clock = SystemClock::elapsedRealtime,
            focus = AudioFocusController(this, mainLooper),
            artwork = { path -> scope.future { notificationArtwork.load(path) } },
        )
        val resolver = RoomTrackResolver(graph.trackDao)
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        becomingNoisy = BecomingNoisyHandler(this, player)
        session = MediaSession.Builder(this, player)
            .setCallback(ResolverCallback(resolver))
            .setSessionActivity(sessionActivity)
            .build()
        startQueuePersistence(graph.queuePersistence, resolver, player)
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_notification) },
        )
        routes.setRouteListener { engine?.onOutputRouteChanged() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveQueueNow()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroyed = true
        // Before the player is released. The consumer finishes the write after the service is gone.
        saveQueueNow()
        queueSaves.close()
        routeSource?.setRouteListener(null)
        routeSource = null
        scope.cancel()
        becomingNoisy?.release()
        becomingNoisy = null
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        // The player's release already asks the engine to release; this call is the
        // guarantee, and a second one is a no-op. Posted before quit, so it still runs.
        engine?.release()
        engine = null
        // The engine's release posts no status, so clear the one the UI sees here.
        (application as MireliaApplication).graph.outputStatus.value = OutputStatus.NONE
        scheduler.quit()
        super.onDestroy()
    }

    private fun startQueuePersistence(persistence: QueuePersistence, resolver: TrackResolver, player: Player) {
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            for (snapshot in queueSaves) {
                try {
                    persistence.save(snapshot)
                } catch (e: Exception) {
                    // A failed save only means the next resume starts from an older queue.
                    Log.w(QUEUE_TAG, "Saving the queue failed", e)
                }
            }
        }
        restoredQueue = scope.async {
            try {
                persistence.restore(resolver)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(QUEUE_TAG, "Reading the saved queue failed", e)
                null
            }
        }
        scope.launch {
            val restored = restoredQueue.await()
            // A user who started something before the load finished keeps what they started.
            if (restored != null && player.mediaItemCount == 0) {
                applyModes(player, restored)
                player.setMediaItems(restored.items.mediaItems, restored.items.startIndex, restored.items.startPositionMs)
            }
            queueRestoreSettled = true
        }
        player.addListener(
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    // Pausing, stopping, a new current item, a seek, an edit of the queue, shuffle or repeat.
                    val changed = events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                    ) || (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !player.isPlaying)
                    if (changed) scheduleQueueSave()
                }
            },
        )
    }

    private fun scheduleQueueSave() {
        if (!queueRestoreSettled) return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DEBOUNCE_MS)
            session?.let { queueSaves.trySend(snapshotOf(it.player)) }
        }
    }

    /** Saves without waiting for the debounce. */
    private fun saveQueueNow() {
        saveJob?.cancel()
        if (queueRestoreSettled) session?.let { queueSaves.trySend(snapshotOf(it.player)) }
    }

    private fun snapshotOf(player: Player) = QueueSnapshot(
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

    // The restored items carry neither mode, so they are set on the player beside them.
    private fun applyModes(player: Player, restored: RestoredQueue) {
        player.shuffleModeEnabled = restored.shuffle
        player.repeatMode = when (restored.repeat) {
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        }
    }

    /** Sends every item a controller adds through [resolver], which drops what it does not know. */
    private inner class ResolverCallback(private val resolver: TrackResolver) : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = scope.future {
            resolver.resolve(mediaItems.map { it.mediaId }).also { resolved ->
                // A request whose items were all dropped is rejected, not an empty success.
                require(resolved.isNotEmpty() || mediaItems.isEmpty()) { NONE_KNOWN }
            }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val ids = mediaItems.map { it.mediaId }
            val resolved = resolver.resolve(ids)
            require(resolved.isNotEmpty() || ids.isEmpty()) { NONE_KNOWN }
            withStart(ids, resolved, startIndex, startPositionMs)
        }

        // Called for a play request on an empty player, as after process death when a media
        // button starts the service. Media3 puts the items in the player and plays.
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val restored = checkNotNull(restoredQueue.await()) { "No saved queue to resume" }
            applyModes(mediaSession.player, restored)
            restored.items
        }
    }

    private companion object {
        const val OUTPUT_TAG = "MireliaOutput"
        const val QUEUE_TAG = "MireliaQueue"

        /** Pause between the last change of the queue and its save. */
        const val SAVE_DEBOUNCE_MS = 1_000L
        const val NONE_KNOWN = "None of the requested items is in the library"
    }
}
