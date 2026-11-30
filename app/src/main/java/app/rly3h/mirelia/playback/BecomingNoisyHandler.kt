package app.rly3h.mirelia.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * The app's becoming-noisy handling: pauses [player] when the output route is about to change
 * to the speaker (headphones unplugged, Bluetooth disconnected). The receiver is registered only
 * while the player is meant to be playing, or paused by a focus loss that a gain would resume.
 *
 * Audio focus lives in [AudioFocusController]; this class stays the noisy handler. The pause it
 * causes reaches [AudioFocusPolicy] through [EnginePlayer.pauseForBecomingNoisy], so a later
 * focus gain does not resume it. During a focus pause the broadcast only clears the pending
 * resume; the pause keeps its reason.
 */
@OptIn(UnstableApi::class)
class BecomingNoisyHandler(private val context: Context, private val player: EnginePlayer) : Player.Listener {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                player.pauseForBecomingNoisy()
                // Clearing a pending focus resume changes no player state, so no event follows.
                update()
            }
        }
    }
    private var registered = false

    init {
        player.addListener(this)
        update()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
            )
        ) {
            update()
        }
    }

    /** Stops listening and unregisters the receiver. */
    fun release() {
        player.removeListener(this)
        setRegistered(false)
    }

    private fun update() {
        // Buffering counts: the engine may be reloading after a device change while still playing.
        // A focus pause that will resume counts too: an unplug in between must cancel the resume.
        val active = (player.playWhenReady || player.isFocusResumePending) &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        setRegistered(active)
    }

    private fun setRegistered(value: Boolean) {
        if (value == registered) return
        registered = value
        if (value) {
            // The broadcast is protected: only the system can send it, so it reaches a receiver
            // that is not exported. It is delivered on the player's looper, where pausing is legal.
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                null,
                Handler(player.applicationLooper),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } else {
            context.unregisterReceiver(receiver)
        }
    }
}
