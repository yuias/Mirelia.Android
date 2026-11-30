package app.rly3h.mirelia.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentPathsTest {
    private val authority = "com.android.externalstorage.documents"

    @Test
    fun primaryDocIdMapsToEmulated0() {
        assertEquals(
            "/storage/emulated/0/Music",
            DocumentPaths.filesystemDirOf("content://$authority/document/primary%3AMusic%2Fa.m3u8"),
        )
        assertEquals("/storage/emulated/0", DocumentPaths.filesystemDirOf("content://$authority/document/primary%3Aa.m3u8"))
    }

    @Test
    fun sdCardDocIdMapsToStorageVolume() {
        assertEquals(
            "/storage/1A2B-3C4D/dir/sub",
            DocumentPaths.filesystemDirOf("content://$authority/document/1A2B-3C4D%3Adir%2Fsub%2Fa.m3u"),
        )
    }

    @Test
    fun otherAuthorityNull() {
        assertNull(DocumentPaths.filesystemDirOf("content://com.android.providers.downloads.documents/document/primary%3AMusic%2Fa.m3u"))
        assertNull(DocumentPaths.filesystemDirOf("content://media/external/file/42"))
        assertNull(DocumentPaths.filesystemDirOf("file:///storage/emulated/0/Music/a.m3u"))
        assertNull(DocumentPaths.filesystemDirOf("not a uri"))
    }

    @Test
    fun documentInsideTreeUsesTheDocumentId() {
        assertEquals(
            "/storage/emulated/0/Music/Lists",
            DocumentPaths.filesystemDirOf(
                "content://$authority/tree/primary%3AMusic/document/primary%3AMusic%2FLists%2Fa.m3u8",
            ),
        )
    }

    @Test
    fun unmappableIdsGiveNull() {
        // A tree without a document, the app's "home" volume, and an id without a volume.
        assertNull(DocumentPaths.filesystemDirOf("content://$authority/tree/primary%3AMusic"))
        assertNull(DocumentPaths.filesystemDirOf("content://$authority/document/home%3Aa.m3u"))
        assertNull(DocumentPaths.filesystemDirOf("content://$authority/document/a.m3u"))
    }

    @Test
    fun percentDecodingKeepsPlusAndNonAscii() {
        assertEquals(
            "/storage/emulated/0/Music/R+B/音楽",
            DocumentPaths.filesystemDirOf(
                "content://$authority/document/primary%3AMusic%2FR+B%2F%E9%9F%B3%E6%A5%BD%2Fa.m3u8",
            ),
        )
    }
}
