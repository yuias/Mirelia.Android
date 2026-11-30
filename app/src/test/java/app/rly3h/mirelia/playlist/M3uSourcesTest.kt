package app.rly3h.mirelia.playlist

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.settings.RootRemap
import app.rly3h.mirelia.ui.testTrack
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class M3uSourcesTest {
    private val authority = "content://com.android.externalstorage.documents"
    private val listUri = "$authority/document/primary%3AMusic%2Flist.m3u8"

    private lateinit var db: MireliaDatabase
    private lateinit var access: FakeDocumentAccess
    private lateinit var sources: M3uSources
    private lateinit var repository: PlaylistRepository
    private val legacyCalls = mutableListOf<String?>()
    private var hint: String? = "jp"
    private var remaps = emptyList<RootRemap>()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), MireliaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        access = FakeDocumentAccess()
        repository = PlaylistRepository(db.playlistDao())
        sources = M3uSources(
            access,
            { bytes, hintTld ->
                legacyCalls += hintTld
                String(bytes, charset("Shift_JIS"))
            },
            db.m3uSourceDao(),
            db.trackDao(),
            repository,
            remaps = { remaps },
            hintTld = { hint },
        )
    }

    @After
    fun tearDown() = db.close()

    private fun read(uri: String) = runBlocking { sources.read(uri) }

    @Test
    fun utf8ReadDirectly() {
        access.addFile(listUri, "list.m3u8", "音楽/曲.flac\n".toByteArray())
        access.addFile(
            "$authority/document/b",
            "b.m3u",
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "a.flac\n".toByteArray(),
        )

        assertEquals("音楽/曲.flac\n", read(listUri))
        // The byte order mark is dropped, and an .m3u that is valid UTF-8 never reaches the legacy decoder.
        assertEquals("a.flac\n", read("$authority/document/b"))
        assertTrue(legacyCalls.isEmpty())
    }

    @Test
    fun invalidUtf8M3uUsesLegacyDecoder() {
        val uri = "$authority/document/legacy"
        access.addFile(uri, "old.M3U", "音楽\\曲.flac\n".toByteArray(charset("Shift_JIS")))

        assertEquals("音楽\\曲.flac\n", read(uri))
        assertEquals(listOf<String?>("jp"), legacyCalls)
    }

    @Test
    fun invalidUtf8M3u8IsNotDecodedAsLegacy() {
        access.addFile(listUri, "list.m3u8", byteArrayOf('a'.code.toByte(), 0xFF.toByte(), '\n'.code.toByte()))

        assertEquals("a\uFFFD\n", read(listUri))
        assertTrue(legacyCalls.isEmpty())
    }

    @Test
    fun readIsCappedBeforeDecoding() {
        val line = "Music/track.flac\n".toByteArray()
        val big = ByteArray(M3uSources.MAX_BYTES + 100) { line[it % line.size] }
        // The cut would fall inside a three-byte character, which must not make the text invalid UTF-8.
        big[M3uSources.MAX_BYTES - 2] = 0xE9.toByte()
        big[M3uSources.MAX_BYTES - 1] = 0x9F.toByte()
        access.addFile(listUri, "big.m3u8", big)

        val text = read(listUri)!!

        assertEquals(M3uSources.MAX_BYTES + 1, access.lastReadLimit)
        assertTrue(text.length <= M3uParser.MAX_CHARS)
        assertTrue(text.endsWith("\n"))
        assertFalse('\uFFFD' in text)
        assertTrue(legacyCalls.isEmpty())
    }

    @Test
    fun revokedUriReportedUnavailable() {
        access.addFile(listUri, "list.m3u8", "a.flac\n".toByteArray())
        val id = runBlocking { sources.add(listUri, isTree = false) }!!
        val entity = runBlocking { sources.source(id) }!!
        assertTrue(runBlocking { sources.inspect(entity) }.available)

        // The permission is lost: the system drops the grant, and reading fails.
        access.permissions.clear()
        access.files.remove(listUri)

        assertFalse(runBlocking { sources.inspect(entity) }.available)
        assertNull(runBlocking { sources.resolve(listUri) })
        assertNull(read(listUri))
        assertNull(runBlocking { sources.import(listUri, "Gone") })
        assertTrue(runBlocking { repository.playlists.first() }.isEmpty())
    }

    @Test
    fun deletedFileUnderHeldPermissionIsUnavailable() {
        access.addFile(listUri, "list.m3u8", "a.flac\n".toByteArray())
        val entity = runBlocking { sources.source(runBlocking { sources.add(listUri, isTree = false) }!!) }!!

        access.files.remove(listUri)

        assertFalse(runBlocking { sources.inspect(entity) }.available)
    }

    @Test
    fun importStoresOnlyResolved() {
        runBlocking {
            db.trackDao().upsertAll(
                listOf(
                    testTrack("/storage/emulated/0/Music/a.flac", "A"),
                    testTrack("/storage/emulated/0/Music/sub/b.flac", "B"),
                ),
            )
        }
        // "a.flac" has a single segment, so only the directory of the playlist file can resolve it.
        access.addFile(listUri, "list.m3u8", "#EXTM3U\na.flac\nmissing.flac\nsub/b.flac\na.flac\n".toByteArray())

        val result = runBlocking { sources.import(listUri, "Mix") }!!

        assertEquals(3, result.trackCount)
        assertEquals(listOf(UnresolvedEntry(3, "missing.flac")), result.unresolved)
        val tracks = runBlocking { repository.tracks(result.playlistId).first() }
        assertEquals(listOf("A", "B", "A"), tracks.map { it.title })
        assertEquals(listOf("Mix"), runBlocking { repository.playlists.first() }.map { it.name })
    }

    @Test
    fun remapsApplyToAbsoluteEntries() {
        runBlocking { db.trackDao().upsertAll(listOf(testTrack("/storage/emulated/0/Music/a.flac", "A"))) }
        val windowsMusic = "D:" + "\\Music"
        remaps = listOf(RootRemap(windowsMusic, "/storage/emulated/0/Music"))
        access.addFile("$authority/document/other", "x.m3u", "$windowsMusic\\a.flac\n".toByteArray())

        val resolution = runBlocking { sources.resolve("$authority/document/other") }!!

        assertEquals(listOf("/storage/emulated/0/Music/a.flac"), resolution.resolved)
        assertEquals(listOf("A"), runBlocking { sources.songs(resolution.resolved) }.map { it.title })
    }

    @Test
    fun addPersistsPermissionAndKeepsOneRowPerUri() {
        access.files[listUri] = ByteArray(0)
        access.names[listUri] = "list.m3u8"
        access.temporaryGrants += listUri

        val first = runBlocking { sources.add(listUri, isTree = false) }!!
        val again = runBlocking { sources.add(listUri, isTree = false) }

        assertEquals(first, again)
        assertTrue(listUri in access.permissions)
        assertEquals(emptyList<String>(), access.released)
        val rows = runBlocking { sources.sources.first() }
        assertEquals(listOf("list.m3u8"), rows.map { it.displayName })
    }

    @Test
    fun addStoresNothingWhenThePermissionCannotBePersisted() {
        access.addFile(listUri, "list.m3u8", ByteArray(0))
        access.refusePersisting = true

        assertNull(runBlocking { sources.add(listUri, isTree = false) })
        assertTrue(runBlocking { sources.sources.first() }.isEmpty())
    }

    @Test
    fun addOfAnUnqueryableUriTakesNoPermissionAndKeepsAnExistingOne() {
        access.addFile(listUri, "list.m3u8", ByteArray(0))
        val id = runBlocking { sources.add(listUri, isTree = false) }!!

        // The provider cannot name the document any more, as when the picker was cancelled halfway.
        access.names.remove(listUri)
        assertNull(runBlocking { sources.add(listUri, isTree = false) })
        assertEquals(emptyList<String>(), access.released)
        assertTrue(listUri in access.permissions)
        assertEquals(listOf(id), runBlocking { sources.sources.first() }.map { it.id })

        val other = "$authority/document/other"
        access.temporaryGrants += other
        assertNull(runBlocking { sources.add(other, isTree = false) })
        assertFalse(other in access.permissions)
    }

    @Test
    fun removeReleasesPermission() {
        access.addFile(listUri, "list.m3u8", ByteArray(0))
        val id = runBlocking { sources.add(listUri, isTree = false) }!!

        runBlocking { sources.remove(id) }

        assertEquals(listOf(listUri), access.released)
        assertTrue(runBlocking { sources.sources.first() }.isEmpty())
    }

    @Test
    fun folderListsPlaylistFilesByName() {
        val tree = "$authority/tree/primary%3ALists"
        access.trees[tree] = listOf(
            DocumentChild("$tree/document/b", "b.M3U"),
            DocumentChild("$tree/document/cover", "cover.jpg"),
            DocumentChild("$tree/document/a", "A.m3u8"),
        )
        access.names[tree] = "Lists"
        access.temporaryGrants += tree
        val entity = runBlocking { sources.source(runBlocking { sources.add(tree, isTree = true) }!!) }!!

        val linked = runBlocking { sources.inspect(entity) }

        assertTrue(linked.available)
        assertEquals(listOf("A.m3u8", "b.M3U"), linked.children.map { it.displayName })
        access.trees.remove(tree)
        assertFalse(runBlocking { sources.inspect(entity) }.available)
    }

    @Test
    fun playlistNameDropsTheExtension() {
        assertEquals("Road trip", playlistNameOf("Road trip.m3u8"))
        assertEquals("a", playlistNameOf("a.M3U"))
        assertEquals(".m3u", playlistNameOf(".m3u"))
        assertEquals("notes.txt", playlistNameOf("notes.txt"))
    }
}
