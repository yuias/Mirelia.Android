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

@RunWith(RobolectricTestRunner::class)
class BecomingNoisyHandlerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val api = FakeEngineApi()
    private val scheduler = VirtualScheduler()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val player = EnginePlayer(
        engineFactory = { listener ->
            AudioEngine(api, scheduler, { scheduler.nowMs }, Executor { mainHandler.post(it) }, listener)
        },
        clock = { scheduler.nowMs },
        random = Random(1),
    )
    private val handler = BecomingNoisyHandler(app, player)
    private val reasons = mutableListOf<Int>()

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) reasons += reason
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

    private fun track(n: Int) = MediaItem.Builder()
        .setMediaId("/music/$n.flac")
        .setMediaMetadata(MediaMetadata.Builder().setDurationMs(200_000).build())
        .build()

    private fun receiverRegistered() = shadowOf(app).registeredReceivers.any { wrapper ->
        wrapper.intentFilter.hasAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
    }

    private fun sendNoisy() {
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        settle()
    }

    private fun startPlaying() {
        player.setMediaItems(listOf(track(1), track(2)), 0, 0)
        player.prepare()
        player.play()
        settle()
    }

    @Test
    fun noisyBroadcastWhilePlayingPausesWithNoisyReason() {
        startPlaying()
        assertTrue(receiverRegistered())

        sendNoisy()

        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY), reasons)
        assertEquals("pause", api.callNames().last { it == "play" || it == "pause" })
        assertFalse(receiverRegistered())
    }

    @Test
    fun noReceiverWhilePausedOrBeforePlaying() {
        assertFalse(receiverRegistered())
        player.setMediaItems(listOf(track(1)), 0, 0)
        player.prepare()
        settle()
        assertFalse(receiverRegistered())

        startPlaying()
        assertTrue(receiverRegistered())
        player.pause()
        settle()
        assertFalse(receiverRegistered())

        // A broadcast that arrives anyway changes nothing: the user's pause keeps its reason.
        sendNoisy()
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST), reasons)
    }

    @Test
    fun resumeRegistersAgain() {
        startPlaying()
        sendNoisy()
        assertFalse(receiverRegistered())

        player.play()
        settle()
        assertTrue(receiverRegistered())
        assertTrue(player.playWhenReady)
    }

    @Test
    fun releaseUnregistersWhilePlaying() {
        startPlaying()
        assertTrue(receiverRegistered())

        handler.release()

        assertFalse(receiverRegistered())
    }
}
