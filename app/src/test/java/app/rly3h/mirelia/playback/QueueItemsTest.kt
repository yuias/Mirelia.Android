package app.rly3h.mirelia.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.FakeEngineApi
import app.rly3h.mirelia.engine.VirtualScheduler
import java.util.concurrent.Executor
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class QueueItemsTest {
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

    private fun track(path: String, title: String? = null, artist: String? = null) = MediaItem.Builder()
        .setMediaId(path)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setDurationMs(200_000).build())
        .build()

    private fun load(items: List<MediaItem>, startIndex: Int = 0) {
        player.setMediaItems(items, startIndex, 0)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun playlistOrderWithoutShuffle() {
        load(listOf(track("/music/a.flac", "A", "Artist"), track("/music/b.flac"), track("/music/c.flac")))

        val queue = queueItemsOf(player.currentTimeline, shuffle = false)

        assertEquals(listOf(0, 1, 2), queue.map { it.index })
        assertEquals("A", queue[0].title)
        assertEquals("Artist", queue[0].artist)
        // Without a title the file name stands in.
        assertEquals("b.flac", queue[1].title)
        assertEquals("", queue[1].artist)
        assertEquals("/music/c.flac", queue[2].artworkPath)
    }

    @Test
    fun shuffleOrderIsTheTimelinesAndIndicesStayPlaylistIndices() {
        load((0..7).map { track("/music/$it.flac") }, startIndex = 3)
        player.shuffleModeEnabled = true
        shadowOf(Looper.getMainLooper()).idle()

        val queue = queueItemsOf(player.currentTimeline, shuffle = true)

        val timeline = player.currentTimeline
        val walk = generateSequence(timeline.getFirstWindowIndex(true)) {
            timeline.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, true).takeIf { next -> next != C.INDEX_UNSET }
        }.toList()
        assertEquals(walk, queue.map { it.index })
        assertEquals((0..7).toList(), queue.map { it.index }.sorted())
        assertEquals(3, queue.first().index)
        assertNotEquals((0..7).toList(), queue.map { it.index })
        queue.forEach { assertEquals("/music/${it.index}.flac", it.artworkPath) }
    }

    @Test
    fun aFileQueuedTwiceGetsDistinctIdsThatDoNotDependOnTheOrder() {
        val items = listOf("/music/a.flac", "/music/b.flac", "/music/a.flac", "/music/c.flac", "/music/a.flac").map { track(it) }
        load(items)

        val plain = queueItemsOf(player.currentTimeline, shuffle = false)
        player.shuffleModeEnabled = true
        shadowOf(Looper.getMainLooper()).idle()
        val shuffled = queueItemsOf(player.currentTimeline, shuffle = true)

        assertEquals(5, plain.map { it.id }.toSet().size)
        assertEquals(plain.associate { it.index to it.id }, shuffled.associate { it.index to it.id })
        assertEquals(listOf("/music/a.flac#1", "/music/a.flac#2", "/music/a.flac#3"), plain.filter { it.artworkPath == "/music/a.flac" }.map { it.id })
    }

    @Test
    fun emptyTimelineHasNoEntries() {
        assertEquals(emptyList<QueueItem>(), queueItemsOf(player.currentTimeline, shuffle = true))
    }
}
