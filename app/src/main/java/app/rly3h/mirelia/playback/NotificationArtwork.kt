package app.rly3h.mirelia.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.rly3h.mirelia.library.ArtworkSource
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Builds the artwork of the notification and the media session: the embedded picture of a
 * track, re-encoded as a JPEG of at most [MAX_SIDE_PX] on its longer side. The picture goes
 * to other processes through the session, so it must stay small.
 */
class NotificationArtwork(
    private val source: ArtworkSource,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** The JPEG for the file at [path]; null when it has no artwork or the picture cannot be decoded. */
    suspend fun load(path: String): ByteArray? = withContext(ioDispatcher) {
        source.read(path)?.let(::encode)
    }

    internal companion object {
        const val MAX_SIDE_PX = 512
        private const val JPEG_QUALITY = 85

        fun encode(bytes: ByteArray): ByteArray? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val longSide = maxOf(bounds.outWidth, bounds.outHeight)
            if (longSide <= 0) return null
            // Decodes at the largest power-of-two reduction that stays at or above the target.
            var sample = 1
            while (longSide / (sample * 2) >= MAX_SIDE_PX) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return null
            val scale = MAX_SIDE_PX.toFloat() / maxOf(decoded.width, decoded.height)
            val bitmap = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }
            val out = ByteArrayOutputStream()
            val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            if (bitmap !== decoded) bitmap.recycle()
            decoded.recycle()
            return if (ok) out.toByteArray() else null
        }
    }
}
