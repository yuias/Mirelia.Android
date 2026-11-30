package app.rly3h.mirelia.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.EngineEvent
import app.rly3h.mirelia.engine.EnginePosition
import app.rly3h.mirelia.engine.EngineState
import app.rly3h.mirelia.engine.EventKind
import app.rly3h.mirelia.engine.FakeEngineApi
import app.rly3h.mirelia.engine.VirtualScheduler
import java.util.concurrent.Executor
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class EnginePlayerTest {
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

    private fun track(n: Int, durationMs: Long = 200_000) = MediaItem.Builder()
        .setMediaId("/music/$n.flac")
        .setMediaMetadata(MediaMetadata.Builder().setDurationMs(durationMs).build())
        .build()

    /** Runs the engine thread and the main looper until neither has work left. */
    private fun settle(ms: Long = 0) {
        scheduler.advanceBy(ms)
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            scheduler.advanceBy(0)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun startPlaying(count: Int = 2, startIndex: Int = 0) {
        player.setMediaItems((1..count).map { track(it) }, startIndex, 0)
        player.prepare()
        player.play()
        settle()
    }

    private fun currentLoads() = api.calls("load").filter { it.args[0] == 0 }

    private fun lastToken() = currentLoads().last().args[3] as Long

    /** The last `load(Current)` was followed by a `play`: the engine itself is playing the new item. */
    private fun assertPlayedAfterLastLoad() {
        val lastLoad = api.calls.indexOfLast { it.name == "load" && it.args[0] == 0 }
        assertTrue(api.calls.drop(lastLoad).any { it.name == "play" })
    }

    private fun wakeWith(vararg events: EngineEvent) {
        api.pendingEvents += events
        api.wakeListener!!.invoke()
        settle()
    }

    /** The fake engine reports a position, then wakes the wrapper as the native path does. */
    private fun report(state: EngineState, token: Long) {
        api.script(EnginePosition(state, token, 0, 0, api.position.sampleRate))
        api.wakeListener!!.invoke()
        settle()
    }

    @Test
    fun setItemsPreparePlayLoadsCurrentAndPlays() {
        player.setMediaItems((1..3).map { track(it) }, 1, 0)
        settle()
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertTrue(api.calls("load").isEmpty())

        player.prepare()
        player.play()
        settle()

        val load = currentLoads().single()
        assertEquals("/music/2.flac", load.args[1])
        assertNotEquals(0L, load.args[3])
        assertEquals(1, api.calls("play").size)
        assertEquals(3, player.mediaItemCount)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("/music/2.flac", player.currentMediaItem!!.mediaId)
        assertEquals(200_000L, player.duration)
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.isPlaying)
    }

    @Test
    fun pauseReportsNotPlaying() {
        startPlaying()
        player.pause()
        settle()
        assertEquals("pause", api.callNames().last { it == "play" || it == "pause" })
        assertFalse(player.isPlaying)
        assertEquals(Player.STATE_READY, player.playbackState)
        assertFalse(player.playWhenReady)
    }

    @Test
    fun seekWithinItemCallsEngineSeek() {
        startPlaying()
        val loadsBefore = currentLoads().size
        player.seekTo(30_000)
        settle()
        assertEquals(listOf(30L * 48_000), api.calls("seek").map { it.args[0] })
        assertEquals(loadsBefore, currentLoads().size)
        assertEquals(30_000L, player.currentPosition)

        // The position keeps running while the engine plays.
        settle(2_000)
        assertEquals(32_000L, player.currentPosition)
    }

    @Test
    fun nextLoadsFollowingItem() {
        startPlaying(count = 2)
        val first = lastToken()
        assertTrue(player.hasNextMediaItem())
        player.seekToNextMediaItem()
        settle()

        // The following item was preloaded as Next, so the engine skips into it.
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(1, api.calls("skipToNext").size)
        assertEquals("/music/2.flac", api.calls("load").last().args[1])
        assertNotEquals(first, api.calls("load").last().args[3])
        assertEquals(1, currentLoads().size)
        assertTrue(player.isPlaying)

        // The last item has no next.
        assertFalse(player.hasNextMediaItem())
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        player.seekToNextMediaItem()
        settle()
        assertEquals(1, api.calls("skipToNext").size)
        assertEquals(1, currentLoads().size)
    }

    @Test
    fun currentEndedAdvancesThenEnds() {
        startPlaying(count = 2)
        val first = lastToken()
        report(EngineState.IDLE, first)

        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("/music/2.flac", currentLoads().last().args[1])
        val second = lastToken()
        assertNotEquals(first, second)
        assertEquals(Player.STATE_READY, player.playbackState)

        report(EngineState.IDLE, second)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(2, currentLoads().size)
        assertEquals(Player.STATE_ENDED, player.playbackState)
        assertFalse(player.isPlaying)
    }

    @Test
    fun threeConsecutiveFailuresStopWithError() {
        api.loadResult = { _, _ -> -1 }
        startPlaying(count = 5)

        assertEquals(3, currentLoads().size)
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertNotNull(player.playerError)
        assertFalse(player.isPlaying)
    }

    @Test
    fun twoFailuresThenSuccessKeepsPlaying() {
        var loads = 0
        api.loadResult = { slot, _ -> if (slot == 0 && ++loads <= 2) -1 else 0 }
        startPlaying(count = 5)

        assertEquals(3, currentLoads().size)
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.playerError == null)
        assertTrue(player.isPlaying)
    }

    @Test
    fun replayingSameItemUsesNewToken() {
        startPlaying(count = 1)
        val first = lastToken()
        report(EngineState.IDLE, first)
        assertEquals(Player.STATE_ENDED, player.playbackState)

        player.seekToDefaultPosition()
        settle()

        assertEquals(2, currentLoads().size)
        val second = lastToken()
        assertNotEquals(0L, second)
        assertNotEquals(first, second)
        assertEquals("/music/1.flac", currentLoads().last().args[1])
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.isPlaying)
        assertPlayedAfterLastLoad()
    }

    @Test
    fun queueEndKeepsDeviceForTail() {
        startPlaying(count = 1)
        report(EngineState.IDLE, lastToken())
        assertEquals(Player.STATE_ENDED, player.playbackState)

        assertTrue(api.calls("stop").isEmpty())
        assertTrue(api.calls("closeDevice").isEmpty())
        settle(1_999)
        assertTrue(api.calls("closeDevice").isEmpty())
        settle(1)
        assertTrue(api.calls("stop").isEmpty())
        assertEquals(listOf<Any?>(true), api.calls("closeDevice").map { it.args[0] })
    }

    @Test
    fun userStopStopsEngine() {
        startPlaying()
        player.stop()
        settle()

        assertEquals(1, api.calls("stop").size)
        assertEquals(listOf<Any?>(false), api.calls("closeDevice").map { it.args[0] })
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(2, player.mediaItemCount)
    }

    @Test
    fun seekToInvalidIndexIsIgnored() {
        startPlaying(count = 2)
        val loads = api.calls("load").size
        player.seekTo(5, 0)
        player.seekTo(C.INDEX_UNSET, 0)
        settle()
        assertEquals(loads, api.calls("load").size)
        assertEquals(0, player.currentMediaItemIndex)
        assertTrue(player.isPlaying)
    }

    @Test
    fun failedDeviceRecoveryPausesWithoutCountingOrAdvancing() {
        var loads = 0
        // Only the very first load fails, which leaves one failure on the count.
        api.loadResult = { slot, _ -> if (slot == 0 && ++loads == 1) -1 else 0 }
        val reasons = mutableListOf<Int>()
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                reasons += reason
            }
        })
        startPlaying(count = 4)
        assertEquals(1, player.currentMediaItemIndex)
        reasons.clear()

        // The route is gone and stays gone: the reopen and its retry both fail.
        api.openResult = -8
        wakeWith(EngineEvent(EventKind.DEVICE_LOST, lastToken(), 0, 0))
        settle(500)
        assertEquals(2, currentLoads().size)
        assertEquals(1, player.currentMediaItemIndex)
        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertNull(player.playerError)
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY), reasons)

        // The device loss did not count: two more real failures are needed, not one.
        api.openResult = 0
        wakeWith(EngineEvent(EventKind.ERROR, lastToken(), -1, 0))
        assertEquals(2, player.currentMediaItemIndex)
        assertNull(player.playerError)
        wakeWith(EngineEvent(EventKind.ERROR, lastToken(), -1, 0))
        assertNotNull(player.playerError)
        assertEquals(Player.STATE_IDLE, player.playbackState)
    }

    @Test
    fun recoveredDeviceLossKeepsPlaying() {
        startPlaying(count = 2)
        wakeWith(EngineEvent(EventKind.DEVICE_LOST, lastToken(), 0, 0))
        assertTrue(player.playWhenReady)
        assertTrue(player.isPlaying)
        assertEquals(0, player.currentMediaItemIndex)
        assertNull(player.playerError)
    }

    @Test
    fun failureCountResetsOnlyAfterRealProgress() {
        var loads = 0
        api.loadResult = { slot, _ -> if (slot == 0 && ++loads <= 2) -1 else 0 }
        startPlaying(count = 5)
        // Two failures, then the third entry loaded and plays, still at its start.
        assertEquals(2, player.currentMediaItemIndex)

        settle(5_000)
        api.script(EnginePosition(EngineState.PLAYING, lastToken(), 5L * 48_000, 9_600_000, 48_000))
        api.wakeListener!!.invoke()
        settle()
        assertEquals(5_000L, player.currentPosition)

        // The entry played, so this error is the first failure, not the third.
        wakeWith(EngineEvent(EventKind.ERROR, lastToken(), -1, 0))
        assertEquals(3, player.currentMediaItemIndex)
        assertNull(player.playerError)
        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun addMediaItemsKeepsCurrentEntry() {
        startPlaying(count = 2, startIndex = 1)
        val loads = api.calls("load").size
        player.addMediaItem(0, track(9))
        settle()

        assertEquals(3, player.mediaItemCount)
        assertEquals("/music/9.flac", player.getMediaItemAt(0).mediaId)
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals("/music/2.flac", player.currentMediaItem!!.mediaId)
        assertEquals(loads, api.calls("load").size)
        assertTrue(player.isPlaying)
    }

    @Test
    fun removeCurrentLoadsNewCurrent() {
        startPlaying(count = 3)
        val first = lastToken()
        player.removeMediaItem(0)
        settle()

        assertEquals(2, player.mediaItemCount)
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals("/music/2.flac", currentLoads().last().args[1])
        assertNotEquals(first, lastToken())
        assertPlayedAfterLastLoad()

        // Removing another entry leaves the engine alone.
        val loads = currentLoads().size
        player.removeMediaItem(1)
        settle()
        assertEquals(1, player.mediaItemCount)
        assertEquals(loads, currentLoads().size)

        player.clearMediaItems()
        settle()
        assertEquals(0, player.mediaItemCount)
        assertEquals(1, api.calls("stop").size)
        assertEquals(Player.STATE_IDLE, player.playbackState)
    }

    @Test
    fun moveMediaItemsKeepsCurrentPlaying() {
        startPlaying(count = 3)
        val loads = api.calls("load").size
        player.moveMediaItem(0, 2)
        settle()

        assertEquals(2, player.currentMediaItemIndex)
        assertEquals("/music/1.flac", player.currentMediaItem!!.mediaId)
        assertEquals("/music/2.flac", player.getMediaItemAt(0).mediaId)
        assertEquals(loads, api.calls("load").size)
        assertTrue(player.isPlaying)
    }
}
