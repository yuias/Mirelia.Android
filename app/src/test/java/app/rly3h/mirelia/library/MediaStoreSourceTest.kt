package app.rly3h.mirelia.library

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** A provider that answers every query with no cursor, as a provider that is not ready does. */
class NoCursorProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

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
    fun missingCursorIsNoAnswer() {
        Robolectric.setupContentProvider(NoCursorProvider::class.java, "media")
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver

        assertNull(MediaStoreSource(resolver).queryAll())
    }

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
