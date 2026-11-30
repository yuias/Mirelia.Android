package app.rly3h.mirelia.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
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
class EnginePlayerQueueTest {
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

    private fun lastLoadedPath() = currentLoads().last().args[1] as String

    private fun lastToken() = currentLoads().last().args[3] as Long

    private fun report(state: EngineState, token: Long) {
        api.script(EnginePosition(state, token, 0, 0, api.position.sampleRate))
        api.wakeListener!!.invoke()
        settle()
    }

    /** Window indices in the order Media3 walks them with shuffle on, from the first window. */
    private fun shuffledWalk(): List<Int> {
        val timeline = player.currentTimeline
        val walk = mutableListOf<Int>()
        var index = timeline.getFirstWindowIndex(true)
        while (index != C.INDEX_UNSET) {
            walk += index
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
        }
        return walk
    }

    private fun mediaIdsInPlayOrder() = shuffledWalk().map { player.getMediaItemAt(it).mediaId }

    @Test
    fun shuffleOrderMatchesQueue() {
        startPlaying(count = 6, startIndex = 2)
        val shuffleChanges = mutableListOf<Boolean>()
        player.addListener(object : Player.Listener {
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                shuffleChanges += shuffleModeEnabled
            }
        })
        assertTrue(player.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))

        player.shuffleModeEnabled = true
        settle()

        assertEquals(listOf(true), shuffleChanges)
        assertTrue(player.shuffleModeEnabled)
        // A fresh permutation starts with the current entry and visits every entry once.
        val walk = shuffledWalk()
        assertEquals(2, walk.first())
        assertEquals((0..5).toList(), walk.sorted())
        assertNotEquals(listOf(3, 4, 5, 0, 1), walk.drop(1))
        assertEquals(walk.last(), player.currentTimeline.getLastWindowIndex(true))
        assertEquals(C.INDEX_UNSET, player.previousMediaItemIndex)
        assertEquals(walk[1], player.nextMediaItemIndex)

        // User "next" follows the shuffled order without touching it. Each step moves into the
        // entry preloaded as Next, so the engine skips instead of loading a new Current.
        val loadsBefore = currentLoads().size
        val skipsBefore = api.calls("skipToNext").size
        walk.drop(1).forEach { expected ->
            assertEquals("/music/${expected + 1}.flac", api.calls("load").last().args[1])
            player.seekToNextMediaItem()
            settle()
            assertEquals(expected, player.currentMediaItemIndex)
        }
        assertEquals(loadsBefore, currentLoads().size)
        assertEquals(skipsBefore + 5, api.calls("skipToNext").size)
        assertEquals(walk, shuffledWalk())
        assertFalse(player.hasNextMediaItem())
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))

        // Repeat ALL wraps to the first entry of the same order; going back mirrors it.
        player.repeatMode = Player.REPEAT_MODE_ALL
        settle()
        assertEquals(walk.first(), player.nextMediaItemIndex)
        player.seekToNextMediaItem()
        settle()
        assertEquals(walk.first(), player.currentMediaItemIndex)
        assertEquals(walk.last(), player.previousMediaItemIndex)

        // Turning shuffle off restores the list order and keeps the current entry.
        player.shuffleModeEnabled = false
        settle()
        assertEquals(listOf(true, false), shuffleChanges)
        assertEquals(walk.first(), player.currentMediaItemIndex)
        assertEquals((walk.first() + 1) % 6, player.nextMediaItemIndex)
    }

    @Test
    fun repeatOneRestartsSameItemOnEnd() {
        startPlaying(count = 2)
        val repeatChanges = mutableListOf<Int>()
        player.addListener(object : Player.Listener {
            override fun onRepeatModeChanged(repeatMode: Int) {
                repeatChanges += repeatMode
            }
        })
        assertTrue(player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))
        player.repeatMode = Player.REPEAT_MODE_ONE
        settle()
        assertEquals(listOf(Player.REPEAT_MODE_ONE), repeatChanges)

        val first = lastToken()
        report(EngineState.IDLE, first)

        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(2, currentLoads().size)
        assertEquals("/music/1.flac", lastLoadedPath())
        assertNotEquals(first, lastToken())
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.isPlaying)

        // User navigation does not repeat: next moves on, and the last item has no next.
        player.seekToNextMediaItem()
        settle()
        assertEquals(1, player.currentMediaItemIndex)
        assertFalse(player.hasNextMediaItem())
        report(EngineState.IDLE, lastToken())
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("/music/2.flac", lastLoadedPath())
        assertEquals(4, currentLoads().size)

        // Media3 turns repeat ONE into OFF for navigation, so previous does not wrap either.
        player.seekToPreviousMediaItem()
        settle()
        assertEquals(0, player.currentMediaItemIndex)
        assertFalse(player.hasPreviousMediaItem())
        assertFalse(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
    }

    @Test
    fun previousWrapsOnlyUnderRepeatAll() {
        startPlaying(count = 3)
        assertFalse(player.hasPreviousMediaItem())

        player.repeatMode = Player.REPEAT_MODE_ALL
        settle()
        assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        assertEquals(2, player.previousMediaItemIndex)
        player.seekToPreviousMediaItem()
        settle()
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals("/music/3.flac", lastLoadedPath())
        assertEquals(0, player.nextMediaItemIndex)

        player.repeatMode = Player.REPEAT_MODE_OFF
        settle()
        assertEquals(C.INDEX_UNSET, player.nextMediaItemIndex)
    }

    @Test
    fun moveCurrentItemKeepsPlayback() {
        startPlaying(count = 5, startIndex = 1)
        player.shuffleModeEnabled = true
        settle()
        val order = mediaIdsInPlayOrder()
        val loads = api.calls("load").size
        val token = lastToken()

        player.moveMediaItem(1, 4)
        settle()

        assertEquals(4, player.currentMediaItemIndex)
        assertEquals("/music/2.flac", player.currentMediaItem!!.mediaId)
        assertEquals("/music/1.flac", player.getMediaItemAt(0).mediaId)
        assertEquals("/music/3.flac", player.getMediaItemAt(1).mediaId)
        // The play order is the same sequence of items; only their list positions changed.
        assertEquals(order, mediaIdsInPlayOrder())
        assertEquals(loads, api.calls("load").size)
        assertEquals(token, lastToken())
        assertTrue(player.isPlaying)

        // Moving a range that does not hold the current entry keeps it too.
        player.moveMediaItems(0, 2, 3)
        settle()
        assertEquals("/music/2.flac", player.currentMediaItem!!.mediaId)
        assertEquals(order, mediaIdsInPlayOrder())
        assertEquals(loads, api.calls("load").size)
    }

    @Test
    fun removeCurrentLoadsNextInPlayOrder() {
        startPlaying(count = 6)
        player.shuffleModeEnabled = true
        settle()
        val order = mediaIdsInPlayOrder()
        val first = lastToken()
        assertEquals("/music/1.flac", order.first())
        // The list neighbour must not be what plays next, or the test would not tell them apart.
        assertNotEquals("/music/2.flac", order[1])

        player.removeMediaItem(0)
        settle()

        assertEquals(5, player.mediaItemCount)
        assertEquals(order[1], player.currentMediaItem!!.mediaId)
        assertEquals(order[1], lastLoadedPath())
        assertNotEquals(first, lastToken())
        assertEquals(order.drop(1), mediaIdsInPlayOrder())
        assertTrue(player.isPlaying)
        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun removeCurrentWithNothingAfterEndsUnderRepeatOff() {
        startPlaying(count = 3, startIndex = 2)
        val loads = api.calls("load").size

        player.removeMediaItem(2)
        settle()

        // ExoPlayer's behaviour: the first window becomes current and the state is ENDED.
        assertEquals(2, player.mediaItemCount)
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(Player.STATE_ENDED, player.playbackState)
        assertFalse(player.isPlaying)
        assertEquals(loads, api.calls("load").size)
        assertEquals(1, api.calls("stop").size)

        // Replaying is an explicit seek, as after a natural end.
        player.seekToDefaultPosition()
        settle()
        assertEquals("/music/1.flac", lastLoadedPath())
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.isPlaying)
    }

    @Test
    fun removeCurrentWithNothingAfterWrapsUnderRepeatAll() {
        startPlaying(count = 3, startIndex = 2)
        player.repeatMode = Player.REPEAT_MODE_ALL
        settle()

        player.removeMediaItem(2)
        settle()

        assertEquals(0, player.currentMediaItemIndex)
        assertEquals("/music/1.flac", lastLoadedPath())
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.isPlaying)
    }

    @Test
    fun removeCurrentUnderRepeatOneAdvancesUnlikeExoPlayer() {
        startPlaying(count = 3, startIndex = 1)
        player.repeatMode = Player.REPEAT_MODE_ONE
        settle()

        player.removeMediaItem(1)
        settle()
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("/music/3.flac", lastLoadedPath())
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.isPlaying)

        // Nothing after it: wraps to the first entry, as under repeat ALL.
        player.removeMediaItem(1)
        settle()
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals("/music/1.flac", lastLoadedPath())
        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun removeCurrentWithNothingAfterStaysIdleWhenNotPrepared() {
        player.setMediaItems((1..3).map { track(it) }, 2, 0)
        player.removeMediaItem(2)
        settle()
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertTrue(api.calls("load").isEmpty())

        player.prepare()
        player.play()
        settle()
        assertEquals(Player.STATE_READY, player.playbackState)
        assertEquals("/music/1.flac", lastLoadedPath())
        assertTrue(player.isPlaying)

        // The engine events of the loaded entry are honoured: ending it advances.
        report(EngineState.IDLE, lastToken())
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("/music/2.flac", lastLoadedPath())
        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun removeCurrentWhileEndedStaysEnded() {
        startPlaying(count = 2)
        report(EngineState.IDLE, lastToken())
        report(EngineState.IDLE, lastToken())
        assertEquals(Player.STATE_ENDED, player.playbackState)
        player.addMediaItem(track(9))
        settle()
        assertEquals(Player.STATE_ENDED, player.playbackState)
        val loads = api.calls("load").size

        player.removeMediaItem(1)
        settle()

        assertEquals(2, player.mediaItemCount)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("/music/9.flac", player.currentMediaItem!!.mediaId)
        assertEquals(Player.STATE_ENDED, player.playbackState)
        assertEquals(loads, api.calls("load").size)
        assertTrue(api.calls("stop").isEmpty())
        assertFalse(player.isPlaying)
    }

    @Test
    fun addItemsAppearInTimeline() {
        startPlaying(count = 3, startIndex = 1)
        val loads = api.calls("load").size
        val currentLoadsBefore = currentLoads().size

        player.addMediaItems(1, listOf(track(8), track(9)))
        settle()

        assertEquals(5, player.mediaItemCount)
        assertEquals(
            listOf("/music/1.flac", "/music/8.flac", "/music/9.flac", "/music/2.flac", "/music/3.flac"),
            (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId },
        )
        assertEquals(3, player.currentMediaItemIndex)
        assertEquals(loads, api.calls("load").size)
        assertTrue(player.isPlaying)

        // Under shuffle the added entries are still going to be played: they come after the
        // current entry in play order.
        player.shuffleModeEnabled = true
        settle()
        player.addMediaItems(0, listOf(track(7)))
        settle()
        val order = mediaIdsInPlayOrder()
        assertEquals(6, order.size)
        assertEquals("/music/2.flac", order.first())
        assertEquals(1, order.count { it == "/music/7.flac" })
        // Only Next loads follow the new order; the current entry is not reloaded.
        assertEquals(currentLoadsBefore, currentLoads().size)
    }

    @Test
    fun addToEmptyQueueLoadsFirstItemWhenPrepared() {
        player.prepare()
        player.play()
        settle()
        assertTrue(api.calls("load").isEmpty())

        player.addMediaItems(listOf(track(4), track(5)))
        settle()

        assertEquals(0, player.currentMediaItemIndex)
        assertEquals("/music/4.flac", lastLoadedPath())
        assertTrue(player.isPlaying)
    }

    @Test
    fun replaceMediaItemsSwapsRangeAndLoadsReplacementForCurrent() {
        startPlaying(count = 3, startIndex = 1)

        player.replaceMediaItems(1, 2, listOf(track(8)))
        settle()

        assertEquals(
            listOf("/music/1.flac", "/music/8.flac", "/music/3.flac"),
            (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId },
        )
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("/music/8.flac", lastLoadedPath())
        assertTrue(player.isPlaying)
    }
}
