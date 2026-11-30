package app.rly3h.mirelia.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.rly3h.mirelia.library.ArtworkSource
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotificationArtworkTest {
    private fun png(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun decodeBounds(bytes: ByteArray) =
        BitmapFactory.Options().apply { inJustDecodeBounds = true }
            .also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }

    @Test
    fun shrinksLargeArtworkToAJpegOfAtMost512Px() = runBlocking {
        val loader = NotificationArtwork({ png(1800, 1200) })

        val jpeg = loader.load("/music/a.flac")!!

        val bounds = decodeBounds(jpeg)
        assertEquals("image/jpeg", bounds.outMimeType)
        assertEquals(512, bounds.outWidth)
        assertEquals(341, bounds.outHeight)
    }

    @Test
    fun keepsSmallArtworkAtItsSize() = runBlocking {
        val jpeg = NotificationArtwork({ png(300, 200) }).load("/music/a.flac")!!

        val bounds = decodeBounds(jpeg)
        assertEquals("image/jpeg", bounds.outMimeType)
        assertEquals(300, bounds.outWidth)
        assertEquals(200, bounds.outHeight)
    }

    @Test
    fun returnsNullWithoutArtworkOrForUndecodableBytes() = runBlocking {
        assertNull(NotificationArtwork(ArtworkSource { null }).load("/music/none.flac"))
        assertNull(NotificationArtwork(ArtworkSource { ByteArray(16) { 7 } }).load("/music/bad.flac"))
    }
}
