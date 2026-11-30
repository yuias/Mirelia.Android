package app.rly3h.mirelia.playback

import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.Call
import app.rly3h.mirelia.engine.EngineEvent
import app.rly3h.mirelia.engine.EventKind
import app.rly3h.mirelia.engine.FakeEngineApi
import app.rly3h.mirelia.engine.FakeOutputRouting
import app.rly3h.mirelia.engine.MixerEntry
import app.rly3h.mirelia.engine.OutputInfo
import app.rly3h.mirelia.engine.OutputPlan
import app.rly3h.mirelia.engine.PcmFormat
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

/** An [AudioFocus] that records into the engine fake's call list, so the order across both can be asserted. */
internal class FakeAudioFocus(private val calls: MutableList<Call>) : AudioFocus {
    var grant = true
    var onChange: ((Int) -> Unit)? = null

    override fun request(): Boolean {
        calls += Call("focus.request", emptyList())
        return grant
    }

    override fun abandon() {
        calls += Call("focus.abandon", emptyList())
    }

    override fun setListener(onChange: ((change: Int) -> Unit)?) {
        this.onChange = onChange
    }

    fun change(change: Int) = onChange!!.invoke(change)
}

@RunWith(RobolectricTestRunner::class)
class EnginePlayerFocusTest {
    private val api = FakeEngineApi()
    private val routing = FakeOutputRouting(api.calls)
    private val focus = FakeAudioFocus(api.calls)
    private val scheduler = VirtualScheduler()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reasons = mutableListOf<Int>()
    private val player = EnginePlayer(
        engineFactory = { listener ->
            AudioEngine(api, scheduler, { scheduler.nowMs }, Executor { mainHandler.post(it) }, listener, routing)
        },
        clock = { scheduler.nowMs },
        random = Random(1),
        focus = focus,
    ).also {
        it.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                reasons += reason
            }
        })
    }

    private fun track(n: Int) = MediaItem.Builder()
        .setMediaId("/music/$n.flac")
        .setMediaMetadata(MediaMetadata.Builder().setDurationMs(200_000).build())
        .build()

    private fun settle(ms: Long = 0) {
        scheduler.advanceBy(ms)
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            scheduler.advanceBy(0)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun startPlaying() {
        player.setMediaItems(listOf(track(1), track(2)), 0, 0)
        player.prepare()
        player.play()
        settle()
    }

    private fun lastToken() = api.calls("load").last { it.args[0] == 0 }.args[3] as Long

    private fun focusChange(change: Int) {
        focus.change(change)
        settle()
    }

    private fun volumes() = api.calls("setVolume").map { it.args.single() }

    @Test
    fun playRequestsFocusBeforeEnginePlay() {
        player.setMediaItems(listOf(track(1)), 0, 0)
        player.prepare()
        settle()
        assertTrue(api.calls("focus.request").isEmpty())

        player.play()
        settle()

        val names = api.callNames()
        assertEquals(1, api.calls("focus.request").size)
        assertTrue(names.indexOf("focus.request") < names.indexOf("play"))
        assertTrue(player.isPlaying)
    }

    @Test
    fun deniedFocusKeepsPaused() {
        focus.grant = false
        player.setMediaItems(listOf(track(1)), 0, 0)
        player.prepare()
        player.play()
        settle()

        assertEquals(1, api.calls("focus.request").size)
        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertTrue(api.calls("play").isEmpty())

        // A later grant plays.
        focus.grant = true
        player.play()
        settle()
        assertTrue(player.isPlaying)
        assertEquals(1, api.calls("play").size)
    }

    @Test
    fun transientFocusLossPausesPlayerWithFocusReasonAndGainResumes() {
        startPlaying()
        reasons.clear()
        val pauses = api.calls("pause").size

        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)

        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS), reasons)
        assertEquals(pauses + 1, api.calls("pause").size)

        focusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
        assertEquals(2, api.calls("play").size)
        // The resume is not a second request: the focus is held already.
        assertEquals(1, api.calls("focus.request").size)
    }

    @Test
    fun userPauseDuringTransientLossIsNotResumedByGain() {
        startPlaying()
        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)

        player.pause()
        settle()
        focusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertFalse(player.playWhenReady)
        assertEquals(1, api.calls("play").size)
    }

    @Test
    fun permanentLossPausesAbandonsAndGainDoesNotResume() {
        startPlaying()

        focusChange(AudioManager.AUDIOFOCUS_LOSS)

        assertFalse(player.playWhenReady)
        assertEquals(1, api.calls("focus.abandon").size)
        focusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(player.playWhenReady)
    }

    @Test
    fun noisyPauseIsNotResumedByGain() {
        startPlaying()
        reasons.clear()

        player.pauseForBecomingNoisy()
        settle()
        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertFalse(player.playWhenReady)
        assertEquals(1, api.calls("play").size)
        // Neither the loss nor the gain rewrote the reason of the pause.
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY), reasons)
    }

    @Test
    fun deviceLostPauseIsNotResumedByGain() {
        startPlaying()
        reasons.clear()
        api.openResult = -8

        api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, lastToken(), 0, 0)
        api.wakeListener!!.invoke()
        settle(500)
        assertFalse(player.playWhenReady)

        api.openResult = 0
        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertEquals(1, api.calls("play").size)
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY), reasons)
    }

    @Test
    fun duckOnBitPerfectPathPausesAndGainResumes() {
        routing.plan = { bitPerfectPlan }
        api.outputInfo = bitPerfectInfo
        startPlaying()
        reasons.clear()
        val pauses = api.calls("pause").size

        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)

        assertFalse(player.playWhenReady)
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS), reasons)
        assertEquals(pauses + 1, api.calls("pause").size)

        focusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertTrue(player.isPlaying)
        // The bit-perfect path never gets a track volume.
        assertTrue(volumes().isEmpty())
    }

    @Test
    fun duckOnMixedPathLowersEngineVolume() {
        api.outputInfo = floatInfo
        startPlaying()
        val pauses = api.calls("pause").size

        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)

        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
        assertEquals(listOf<Any?>(0.2f), volumes())
        assertEquals(pauses, api.calls("pause").size)

        focusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertEquals(listOf<Any?>(0.2f, 1f), volumes())
        assertEquals(1, api.calls("play").size)
    }

    @Test
    fun focusLossDuringRecoveryRetryCancelsRetry() {
        startPlaying()
        api.openResult = -8
        api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, lastToken(), 0, 0)
        api.wakeListener!!.invoke()
        settle()
        // The first reopen failed; the retry is pending.
        assertEquals(500L, scheduler.pendingDelayMs("recovery"))
        api.openResult = 0
        val opens = api.calls("openDevice").size

        focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        settle(500)

        assertEquals(opens, api.calls("openDevice").size)
        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)

        focusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertEquals(opens + 1, api.calls("openDevice").size)
        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
    }

    @Test
    fun prepareAfterStopRequestsFocusBeforeEnginePlays() {
        startPlaying()
        player.stop()
        settle()
        val mark = api.calls.size

        player.prepare()
        settle()

        val after = api.calls.drop(mark).map { it.name }
        assertEquals(1, after.count { it == "focus.request" })
        assertTrue(after.indexOf("focus.request") < after.indexOf("play"))
        assertTrue(player.isPlaying)
    }

    @Test
    fun prepareAfterStopWithDeniedFocusStaysPaused() {
        startPlaying()
        player.stop()
        settle()
        focus.grant = false
        val mark = api.calls.size
        reasons.clear()

        player.prepare()
        settle()

        assertEquals(1, api.calls.drop(mark).count { it.name == "focus.request" })
        assertTrue(api.calls.drop(mark).none { it.name == "play" })
        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS), reasons)
    }

    @Test
    fun playBeforePrepareRequestsFocusOnce() {
        player.setMediaItems(listOf(track(1)), 0, 0)
        player.play()
        player.prepare()
        settle()

        assertEquals(1, api.calls("focus.request").size)
        assertTrue(player.isPlaying)
    }

    @Test
    fun stopAndReleaseAbandonFocus() {
        startPlaying()

        player.stop()
        settle()
        assertEquals(1, api.calls("focus.abandon").size)

        player.release()
        settle()
        assertEquals(2, api.calls("focus.abandon").size)
        assertEquals(null, focus.onChange)
    }

    private companion object {
        const val USB = 7

        val floatInfo = OutputInfo(48_000, 2, PcmFormat.FLOAT.aaudio, 48_000, 2, PcmFormat.FLOAT.aaudio, 0)
        val bitPerfectInfo =
            OutputInfo(96_000, 2, PcmFormat.I24_PACKED.aaudio, 96_000, 2, PcmFormat.I24_PACKED.aaudio, USB)
        val bitPerfectPlan =
            OutputPlan(PcmFormat.I24_PACKED, USB, MixerEntry(96_000, 2, 3, PcmFormat.I24_PACKED, true))
    }
}
