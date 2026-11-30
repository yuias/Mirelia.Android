package app.rly3h.mirelia.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.EnginePosition
import app.rly3h.mirelia.engine.EngineState
import app.rly3h.mirelia.engine.FakeEngineApi
import app.rly3h.mirelia.engine.VirtualScheduler
import java.util.concurrent.Executor
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class EnginePlayerGaplessTest {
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

    private fun startPlaying(count: Int, startIndex: Int = 0) {
        player.setMediaItems((1..count).map { track(it) }, startIndex, 0)
        player.prepare()
        player.play()
        settle()
    }

    private fun currentLoads() = api.calls("load").filter { it.args[0] == 0 }

    private fun nextLoads() = api.calls("load").filter { it.args[0] == 1 }

    private fun tokenOf(call: app.rly3h.mirelia.engine.Call) = call.args[3] as Long

    private fun pathOf(call: app.rly3h.mirelia.engine.Call) = call.args[1] as String

    private fun report(state: EngineState, token: Long) {
        api.script(EnginePosition(state, token, 0, 0, api.position.sampleRate))
        api.wakeListener!!.invoke()
        settle()
    }

    @Test
    fun preloadsNextAfterStart() {
        startPlaying(count = 3)

        assertEquals(1, currentLoads().size)
        assertEquals("/music/2.flac", pathOf(nextLoads().single()))
        assertNotEquals(tokenOf(currentLoads().single()), tokenOf(nextLoads().single()))

        // Nothing follows the last entry under repeat OFF, so nothing is preloaded for it.
        player.seekToNextMediaItem()
        settle()
        player.seekToNextMediaItem()
        settle()
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(2, nextLoads().size)
        assertTrue(api.calls("clear").isEmpty())
    }

    @Test
    fun advanceViaTokenUpdatesCurrentAndPreloadsFollowing() {
        startPlaying(count = 3)
        val nextToken = tokenOf(nextLoads().single())

        report(EngineState.PLAYING, nextToken)

        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(1, currentLoads().size)
        assertEquals(listOf("/music/2.flac", "/music/3.flac"), nextLoads().map(::pathOf))
        assertNotEquals(nextToken, tokenOf(nextLoads().last()))
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.isPlaying)

        // The new current entry's own end then advances the same way.
        report(EngineState.PLAYING, tokenOf(nextLoads().last()))
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(2, nextLoads().size)
        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun nextRejectedFallsBackToCurrentLoad() {
        api.loadResult = { slot, _ -> if (slot == 1) -2 else 0 }
        startPlaying(count = 3)
        // One attempt, and no retry after the rejection.
        assertEquals(1, nextLoads().size)
        player.repeatMode = Player.REPEAT_MODE_ALL
        settle()
        player.repeatMode = Player.REPEAT_MODE_OFF
        settle()
        assertEquals(1, nextLoads().size)

        report(EngineState.IDLE, tokenOf(currentLoads().single()))

        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(2, currentLoads().size)
        assertEquals("/music/2.flac", pathOf(currentLoads().last()))
        assertEquals(Player.STATE_READY, player.playbackState)
        // The entry after it is offered to the engine again.
        assertEquals("/music/3.flac", pathOf(nextLoads().last()))
    }

    @Test
    fun queueEditReplacesPreload() {
        startPlaying(count = 4)
        assertEquals(listOf("/music/2.flac"), nextLoads().map(::pathOf))

        // An entry inserted right after the current one becomes the preload.
        player.addMediaItems(1, listOf(track(9)))
        settle()
        assertEquals("/music/9.flac", pathOf(nextLoads().last()))
        assertEquals(2, nextLoads().size)

        // Edits that leave the next entry alone do not touch the engine.
        player.addMediaItems(4, listOf(track(8)))
        settle()
        player.moveMediaItem(4, 3)
        settle()
        assertEquals(2, nextLoads().size)

        // Removing the preloaded entry replaces it again.
        player.removeMediaItem(1)
        settle()
        assertEquals("/music/2.flac", pathOf(nextLoads().last()))
        assertEquals(3, nextLoads().size)

        // Repeat ONE makes the current entry its own follower.
        player.repeatMode = Player.REPEAT_MODE_ONE
        settle()
        assertEquals("/music/1.flac", pathOf(nextLoads().last()))

        // With nothing left to follow, the slot is cleared.
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.removeMediaItems(1, player.mediaItemCount)
        settle()
        assertEquals(1, player.mediaItemCount)
        assertEquals(listOf(listOf<Any?>(1)), api.calls("clear").map { it.args }.takeLast(1))
        assertEquals(1, currentLoads().size)
    }

    @Test
    fun userNextUsesSkipToNextWhenPreloaded() {
        startPlaying(count = 3)
        val nextToken = tokenOf(nextLoads().single())

        player.seekToNextMediaItem()
        settle()

        assertEquals(1, api.calls("skipToNext").size)
        assertEquals(1, currentLoads().size)
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue(player.isPlaying)
        assertEquals(Player.STATE_READY, player.playbackState)
        // The following entry is preloaded under a new token.
        assertEquals("/music/3.flac", pathOf(nextLoads().last()))
        assertNotEquals(nextToken, tokenOf(nextLoads().last()))

        // The engine's own report of that advance changes nothing.
        report(EngineState.PLAYING, nextToken)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(2, nextLoads().size)
    }

    @Test
    fun userNextAfterRejectionUsesSetCurrent() {
        api.loadResult = { slot, _ -> if (slot == 1) -2 else 0 }
        startPlaying(count = 3)

        player.seekToNextMediaItem()
        settle()

        assertTrue(api.calls("skipToNext").isEmpty())
        assertEquals(2, currentLoads().size)
        assertEquals("/music/2.flac", pathOf(currentLoads().last()))
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue(player.isPlaying)
    }

    @Test
    fun userJumpToAnotherEntryUsesSetCurrent() {
        startPlaying(count = 4)

        player.seekToDefaultPosition(2)
        settle()

        assertTrue(api.calls("skipToNext").isEmpty())
        assertEquals("/music/3.flac", pathOf(currentLoads().last()))
        assertEquals("/music/4.flac", pathOf(nextLoads().last()))
    }

    @Test
    fun repeatOnePreloadsSameFileWithDistinctToken() {
        player.repeatMode = Player.REPEAT_MODE_ONE
        startPlaying(count = 2)

        val current = currentLoads().single()
        val next = nextLoads().single()
        assertEquals(pathOf(current), pathOf(next))
        assertNotEquals(tokenOf(current), tokenOf(next))
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test
    fun repeatOneWrapDetectedAsAdvance() {
        player.repeatMode = Player.REPEAT_MODE_ONE
        startPlaying(count = 2)
        val first = tokenOf(currentLoads().single())
        val second = tokenOf(nextLoads().single())

        report(EngineState.PLAYING, second)

        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(1, currentLoads().size)
        assertEquals(2, nextLoads().size)
        val third = tokenOf(nextLoads().last())
        assertTrue(third != first && third != second)
        assertTrue(player.isPlaying)
        assertEquals(Player.STATE_READY, player.playbackState)

        // The first token is gone: only the wrap-around's token is current now.
        report(EngineState.PLAYING, third)
        assertEquals(3, nextLoads().size)
        assertFalse(player.playbackState == Player.STATE_ENDED)
    }

    @Test
    fun advanceIntoReplacedPreloadReloadsTheQueueFollower() {
        startPlaying(count = 3)
        // The engine advanced into entry 2, then an edit replaced it as the preload before the
        // player heard about it.
        api.script(EnginePosition(EngineState.PLAYING, tokenOf(nextLoads().single()), 0, 0, api.position.sampleRate))
        player.addMediaItems(1, listOf(track(9)))
        settle()

        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("/music/9.flac", pathOf(currentLoads().last()))
    }

    @Test
    fun advanceIntoRemovedPreloadWithNoFollowerStopsTheEngine() {
        startPlaying(count = 2)
        api.script(EnginePosition(EngineState.PLAYING, tokenOf(nextLoads().single()), 0, 0, api.position.sampleRate))
        player.removeMediaItem(1)
        settle()

        assertEquals(Player.STATE_ENDED, player.playbackState)
        assertEquals(1, api.calls("stop").size)
        assertEquals(1, currentLoads().size)
    }

    @Test
    fun lateReportOfReplacedPreloadReloadsTheQueueFollower() {
        startPlaying(count = 3)
        val old = tokenOf(nextLoads().single())
        // The edit comes first; the engine publishes the token of the item it had already taken
        // up to decode-ahead later.
        player.addMediaItems(1, listOf(track(9)))
        settle()
        report(EngineState.PLAYING, old)

        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(2, currentLoads().size)
        assertEquals("/music/9.flac", pathOf(currentLoads().last()))
    }

    @Test
    fun lateReportOfClearedPreloadEndsWhenNothingFollows() {
        startPlaying(count = 2)
        val old = tokenOf(nextLoads().single())
        player.removeMediaItem(1)
        settle()
        report(EngineState.PLAYING, old)

        assertEquals(Player.STATE_ENDED, player.playbackState)
        assertEquals(1, api.calls("stop").size)
        assertEquals(1, currentLoads().size)
    }
}
