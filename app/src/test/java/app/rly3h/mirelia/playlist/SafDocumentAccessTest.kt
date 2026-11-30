package app.rly3h.mirelia.playlist

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** A document provider that fails with [failure], or answers every query with [rows]. */
class ScriptedDocumentsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
        failure?.let { throw it }
        return MatrixCursor(projection ?: emptyArray()).also { cursor -> rows.forEach { cursor.addRow(it) } }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        var failure: RuntimeException? = null
        var rows: List<Array<Any?>> = emptyList()
    }
}

@RunWith(RobolectricTestRunner::class)
class SafDocumentAccessTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val access = SafDocumentAccess(context)
    private val tree = "content://scripted.documents/tree/lists"
    private val document = "content://scripted.documents/document/list.m3u8"

    @Before
    fun setUp() {
        ScriptedDocumentsProvider.failure = null
        ScriptedDocumentsProvider.rows = emptyList()
        Robolectric.setupContentProvider(ScriptedDocumentsProvider::class.java, "scripted.documents")
    }

    @Test
    fun anyRuntimeFailureOfTheProviderIsUnreadable() {
        val failures = listOf(
            UnsupportedOperationException(),
            IllegalStateException(),
            NullPointerException(),
            SQLiteException(),
            OperationCanceledException(),
            SecurityException(),
            IllegalArgumentException(),
        )
        for (failure in failures) {
            ScriptedDocumentsProvider.failure = failure
            assertNull(failure.toString(), access.displayName(document))
            assertNull(failure.toString(), access.displayName(tree))
            assertThrows(failure.toString(), IOException::class.java) { access.children(tree) }
        }
    }

    @Test
    fun aFailingStreamIsAnIoFailure() {
        val failing = object : InputStream() {
            override fun read(): Int = throw IllegalStateException("provider died")
        }
        shadowOf(context.contentResolver).registerInputStream(Uri.parse(document), failing)

        assertThrows(IOException::class.java) { access.read(document, 10) }
    }

    @Test
    fun childrenKeepOnlyPlaylistFiles() {
        val file = "vnd.android.document/file"
        ScriptedDocumentsProvider.rows = listOf(
            arrayOf("lists/a.m3u8", "a.m3u8", file),
            arrayOf("lists/cover.jpg", "cover.jpg", file),
            // A row without an id would fail to build a URI, so it must be skipped before that.
            arrayOf(null, "notes.txt", file),
            arrayOf("lists/old.M3U", "old.M3U", file),
            arrayOf("lists/folder.m3u", "folder.m3u", DocumentsContract.Document.MIME_TYPE_DIR),
        )

        val children = access.children(tree)

        assertEquals(listOf("a.m3u8", "old.M3U"), children.map { it.displayName })
    }
}
