package app.rly3h.mirelia.library

import android.database.MatrixCursor
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaStoreSourceTest {
    private fun cursor(vararg rows: Array<Any?>) = MatrixCursor(
        arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TITLE,
        ),
    ).also { c -> rows.forEach { c.addRow(it) } }

    @Test
    fun readsPathMtimeSizeFromCursor() {
        val path = "/storage/emulated/0/Music/a.flac"
        val files = MediaStoreSource.readFiles(cursor(arrayOf(7L, path, 1700L, 2048L, 61000L, "A")))
        assertEquals(listOf(DiscoveredFile(7, path, 1700, 2048, 61000, "A")), files)
    }

    @Test
    fun filtersUnsupportedExtensions() {
        val files = MediaStoreSource.readFiles(
            cursor(
                arrayOf(1L, "/m/a.ogg", 1L, 1L, 1L, "a"),
                arrayOf(2L, "/m/b.mp3", 1L, 1L, 1L, "b"),
                arrayOf(3L, "/m/noext", 1L, 1L, 1L, "c"),
                arrayOf(4L, "/m.d/e", 1L, 1L, 1L, "d"),
                arrayOf(5L, null, 1L, 1L, 1L, "e"),
            ),
        )
        assertEquals(listOf(2L), files.map { it.mediaStoreId })
    }

    @Test
    fun extensionFilterIsCaseInsensitive() {
        assertTrue(MediaStoreSource.hasSupportedExtension("/m/A.FLAC"))
        assertTrue(MediaStoreSource.hasSupportedExtension("/m/b.Mp3"))
        assertFalse(MediaStoreSource.hasSupportedExtension("/m/c.ogg"))
    }
}
