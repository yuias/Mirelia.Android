package app.rly3h.mirelia.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.MediaStoreSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaStoreTrackResolverTest {
    /** Stands in for MediaStore: serves [paths] whose exact value is among the selection args. */
    class FakeMediaProvider : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<String>?,
            selection: String?,
            selectionArgs: Array<String>?,
            sortOrder: String?,
        ): Cursor {
            val cursor = MatrixCursor(
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DATA,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.TITLE,
                ),
            )
            val wanted = selectionArgs.orEmpty().toSet()
            paths.forEachIndexed { i, path ->
                if (path in wanted) cursor.addRow(arrayOf<Any?>(i.toLong(), path, 1L, 1L, 1000L, "title $i"))
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0

        companion object {
            val paths = listOf("/m/a.flac", "/m/b.mp3")
        }
    }

    private lateinit var resolver: MediaStoreTrackResolver

    @Before
    fun setUp() {
        Robolectric.buildContentProvider(FakeMediaProvider::class.java).create(MediaStore.AUTHORITY)
        val contentResolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        resolver = MediaStoreTrackResolver(MediaStoreSource(contentResolver))
    }

    private fun resolveIds(vararg ids: String) = runBlocking { resolver.resolve(ids.toList()) }.map { it.mediaId }

    @Test
    fun unknownIdIsDropped() {
        assertEquals(listOf("/m/a.flac", "/m/b.mp3"), resolveIds("/m/a.flac", "/m/x.mp3", "/m/b.mp3"))
    }

    @Test
    fun orderAndRepeatsAreKept() {
        assertEquals(
            listOf("/m/b.mp3", "/m/a.flac", "/m/b.mp3"),
            resolveIds("/m/b.mp3", "/m/a.flac", "/m/b.mp3"),
        )
    }

    @Test
    fun dotDotVariantOfKnownPathIsDropped() {
        assertEquals(listOf("/m/a.flac"), resolveIds("/m/a.flac", "/m/sub/../a.flac"))
    }

    @Test
    fun resolvedItemCarriesMediaStoreTitle() {
        val item = runBlocking { resolver.resolve(listOf("/m/b.mp3")) }.single()
        assertEquals("title 1", item.mediaMetadata.title.toString())
    }
}
