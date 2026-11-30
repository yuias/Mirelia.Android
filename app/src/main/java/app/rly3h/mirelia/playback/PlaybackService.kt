package app.rly3h.mirelia.playback

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future

/**
 * Hosts the [EnginePlayer] and its [MediaSession] so playback outlives the UI. Media3 starts
 * the service in the foreground (type `mediaPlayback`, declared in the manifest) while
 * playback is ongoing and shows its default media notification.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val scheduler = HandlerThreadScheduler()
    private var engine: AudioEngine? = null
    private var session: MediaSession? = null
    private var becomingNoisy: BecomingNoisyHandler? = null
    private var routeSource: AndroidAudioRouteSource? = null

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
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_notification) },
        )
        routes.setRouteListener { engine?.onOutputRouteChanged() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        destroyed = true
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
    }

    private companion object {
        const val OUTPUT_TAG = "MireliaOutput"
        const val NONE_KNOWN = "None of the requested items is in the library"
    }
}
