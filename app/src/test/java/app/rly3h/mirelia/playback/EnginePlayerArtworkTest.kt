package app.rly3h.mirelia.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.FakeEngineApi
import app.rly3h.mirelia.engine.VirtualScheduler
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.Executor
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class EnginePlayerArtworkTest {
    private val api = FakeEngineApi()
    private val scheduler = VirtualScheduler()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val requested = mutableListOf<String>()
    private val pending = HashMap<String, SettableFuture<ByteArray?>>()
    private val player = EnginePlayer(
        engineFactory = { listener ->
            AudioEngine(api, scheduler, { scheduler.nowMs }, Executor { mainHandler.post(it) }, listener)
        },
        clock = { scheduler.nowMs },
        random = Random(1),
        artwork = { path ->
            requested += path
            SettableFuture.create<ByteArray?>().also { pending[path] = it } as ListenableFuture<ByteArray?>
        },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun setTracks() {
        player.setMediaItems((1..2).map { MediaItem.Builder().setMediaId("/music/$it.flac").build() })
        player.prepare()
        idle()
    }

    @Test
    fun loadsArtworkForTheCurrentItemOnly() {
        setTracks()

        assertEquals(listOf("/music/1.flac"), requested)
        assertNull(player.mediaMetadata.artworkData)

        pending.getValue("/music/1.flac").set(byteArrayOf(1, 2, 3))
        idle()

        assertArrayEquals(byteArrayOf(1, 2, 3), player.mediaMetadata.artworkData)
        assertEquals(listOf("/music/1.flac"), requested)
    }

    @Test
    fun dropsAnArtworkResultThatArrivesAfterTheItemChanged() {
        setTracks()
        val first = pending.getValue("/music/1.flac")

        player.seekToNextMediaItem()
        idle()
        first.set(byteArrayOf(9))
        idle()

        assertEquals(listOf("/music/1.flac", "/music/2.flac"), requested)
        assertTrue(first.isCancelled)
        assertNull(player.mediaMetadata.artworkData)

        pending.getValue("/music/2.flac").set(byteArrayOf(4))
        idle()
        assertArrayEquals(byteArrayOf(4), player.mediaMetadata.artworkData)
    }

    @Test
    fun keepsTheItemWithoutArtworkWhenTheLoadFails() {
        setTracks()

        pending.getValue("/music/1.flac").setException(IllegalStateException("decode"))
        idle()

        assertNull(player.mediaMetadata.artworkData)
    }
}
