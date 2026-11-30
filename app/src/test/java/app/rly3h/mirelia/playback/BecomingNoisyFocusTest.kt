package app.rly3h.mirelia.playback

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.FakeEngineApi
import app.rly3h.mirelia.engine.VirtualScheduler
import java.util.concurrent.Executor
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** [BecomingNoisyHandler] on a player that has audio focus. */
@RunWith(RobolectricTestRunner::class)
class BecomingNoisyFocusTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val api = FakeEngineApi()
    private val focus = FakeAudioFocus(api.calls)
    private val scheduler = VirtualScheduler()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val player = EnginePlayer(
        engineFactory = { listener ->
            AudioEngine(api, scheduler, { scheduler.nowMs }, Executor { mainHandler.post(it) }, listener)
        },
        clock = { scheduler.nowMs },
        random = Random(1),
        focus = focus,
    )
    private val handler = BecomingNoisyHandler(app, player)
    private val reasons = mutableListOf<Int>()

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                reasons += reason
            }
        })
    }

    private fun settle() {
        scheduler.advanceBy(0)
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            scheduler.advanceBy(0)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun receiverRegistered() = shadowOf(app).registeredReceivers.any { wrapper ->
        wrapper.intentFilter.hasAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
    }

    private fun startPlaying() {
        player.setMediaItems(
            listOf(1, 2).map {
                MediaItem.Builder().setMediaId("/music/$it.flac")
                    .setMediaMetadata(MediaMetadata.Builder().setDurationMs(200_000).build()).build()
            },
            0,
            0,
        )
        player.prepare()
        player.play()
        settle()
    }

    private fun focusChange(change: Int) {
        focus.change(change)
        settle()
    }

    @Test
    fun receiverStaysRegisteredDuringTransientLossPause() {
        startPlaying()

        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(player.playWhenReady)
        assertTrue(receiverRegistered())

        // The gain resumes, and the receiver follows playWhenReady again.
        focusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(player.isPlaying)
        assertTrue(receiverRegistered())
    }

    @Test
    fun noisyDuringTransientLossIsNotResumedByGain() {
        startPlaying()
        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        reasons.clear()

        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        settle()

        // The pause keeps its reason and the receiver has nothing left to wait for.
        assertTrue(reasons.isEmpty())
        assertFalse(receiverRegistered())
        focusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertEquals(1, api.calls("play").size)
    }

    @Test
    fun noReceiverAfterPermanentLossOrStop() {
        startPlaying()
        focusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(receiverRegistered())

        player.play()
        settle()
        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(receiverRegistered())

        player.stop()
        settle()
        assertFalse(receiverRegistered())
        handler.release()
    }
}
