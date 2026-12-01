package app.rly3h.mirelia.library

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.library.db.TrackDao
import app.rly3h.mirelia.library.db.TrackEntity
import app.rly3h.mirelia.library.db.albumKey
import app.rly3h.mirelia.library.db.artistKey
import app.rly3h.mirelia.playlist.PlaylistRepository
import app.rly3h.mirelia.settings.CharsetHint
import app.rly3h.mirelia.settings.SettingsStore
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private fun file(
    path: String,
    mtimeSec: Long = 100,
    sizeBytes: Long = 1000,
    mediaStoreId: Long = 1,
    durationMs: Long = 5000,
) = DiscoveredFile(mediaStoreId, path, mtimeSec, sizeBytes, durationMs)

class ScanPlannerTest {
    @Test
    fun unchangedFilesSkipped() {
        val a = file("/m/a.flac")
        val plan = ScanPlanner.plan(mapOf(a.path to FileKey(100, 1000)), listOf(a))
        assertEquals(emptyList<DiscoveredFile>(), plan.toRead)
        assertEquals(emptyList<String>(), plan.toDelete)
        assertEquals(listOf(a), plan.unchanged)
    }

    @Test
    fun newChangedAndMissingFilesAreSplit() {
        val existing = mapOf(
            "/m/same.flac" to FileKey(1, 1),
            "/m/mtime.flac" to FileKey(1, 1),
            "/m/size.flac" to FileKey(1, 1),
            "/m/gone.flac" to FileKey(1, 1),
        )
        val discovered = listOf(
            file("/m/same.flac", 1, 1),
            file("/m/mtime.flac", 2, 1),
            file("/m/size.flac", 1, 2),
            file("/m/new.flac", 1, 1),
        )
        val plan = ScanPlanner.plan(existing, discovered)
        assertEquals(listOf("/m/mtime.flac", "/m/size.flac", "/m/new.flac"), plan.toRead.map { it.path })
        assertEquals(listOf("/m/gone.flac"), plan.toDelete)
        assertEquals(listOf("/m/same.flac"), plan.unchanged.map { it.path })
    }

    @Test
    fun rereadSelectsUnchangedFiles() {
        val a = file("/m/a.flac")
        val plan = ScanPlanner.plan(mapOf(a.path to FileKey(100, 1000)), listOf(a), reread = setOf(a.path))
        assertEquals(listOf(a), plan.toRead)
        assertEquals(emptyList<DiscoveredFile>(), plan.unchanged)
    }

    @Test
    fun pathsAreComparedExactly() {
        val plan = ScanPlanner.plan(mapOf("/m/A.flac" to FileKey(100, 1000)), listOf(file("/m/a.flac")))
        assertEquals(listOf("/m/a.flac"), plan.toRead.map { it.path })
        assertEquals(listOf("/m/A.flac"), plan.toDelete)
    }
}

@RunWith(RobolectricTestRunner::class)
class LibraryScannerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dataStoreScope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: MireliaDatabase
    private lateinit var dao: TrackDao
    private lateinit var settings: SettingsStore

    private var discovered: List<DiscoveredFile>? = emptyList()
    private var generations = mapOf("external_primary" to 1L)
    private var queries = 0
    private var canRead = true

    // Paths under /sd/ are on the removable volume "sd"; every other path is on the primary one.
    private var mountedVolumes = setOf("external_primary", "sd")
    private val onDisk = mutableSetOf<String>()

    private val tagsByPath = HashMap<String, TagResult?>()
    // Appended from the scanner's parallel reads, so in no fixed order.
    private val reads = CopyOnWriteArrayList<Pair<String, String?>>()

    private val source = object : DiscoverySource {
        override fun canRead() = canRead

        override fun generations() = generations

        override fun queryAll(): List<DiscoveredFile>? {
            queries++
            return discovered
        }

        override fun isGone(path: String, listedVolumes: Set<String>): Boolean {
            val volume = if (path.startsWith("/sd/")) "sd" else "external_primary"
            return volume in listedVolumes && volume in mountedVolumes && path !in onDisk
        }
    }
    private val reader = TagReader { path, hint ->
        reads += path to hint
        tagsByPath[path]
    }

    private fun scanner() = LibraryScanner(source, reader, dao, settings)

    @Before
    fun open() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MireliaDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = db.trackDao()
        settings = SettingsStore(
            PreferenceDataStoreFactory.create(
                scope = dataStoreScope,
                produceFile = { folder.newFile("settings.preferences_pb").also { it.delete() } },
            ),
        )
    }

    @After
    fun close() {
        db.close()
        dataStoreScope.cancel()
    }

    private fun tag(
        title: String? = "Title",
        artist: String? = null,
        album: String? = null,
        albumArtist: String? = null,
        legacyEncoding: String? = null,
    ) = TagResult(
        title = title, artist = artist, album = album, albumArtist = albumArtist, genre = null,
        year = null, trackNumber = null, discNumber = null, durationMs = 4000, sampleRate = 44100,
        channels = 2, bitDepth = 16, hasArtwork = false, legacyEncoding = legacyEncoding,
    )

    private fun tracks(): Map<String, TrackEntity> = runBlocking { dao.songs().first() }.associateBy { it.path }

    @Test
    fun unchangedFilesSkipped() = runBlocking {
        discovered = listOf(file("/m/a.flac"), file("/m/b.flac"))
        scanner().scan(force = true)
        val ids = tracks().mapValues { it.value.id }
        assertEquals(2, reads.size)

        reads.clear()
        scanner().scan(force = true)

        assertEquals(emptyList<Pair<String, String?>>(), reads.toList())
        assertEquals(ids, tracks().mapValues { it.value.id })
    }

    @Test
    fun mtimeOrSizeChangeTriggersRead() = runBlocking {
        discovered = listOf(file("/m/a.flac"), file("/m/b.flac"), file("/m/c.flac"))
        tagsByPath["/m/a.flac"] = tag(title = "Old")
        scanner().scan(force = true)
        val id = tracks().getValue("/m/a.flac").id

        discovered = listOf(file("/m/a.flac", mtimeSec = 200), file("/m/b.flac", sizeBytes = 2000), file("/m/c.flac"))
        tagsByPath["/m/a.flac"] = tag(title = "New")
        reads.clear()
        scanner().scan(force = true)

        assertEquals(setOf("/m/a.flac", "/m/b.flac"), reads.map { it.first }.toSet())
        assertEquals(2, reads.size)
        val a = tracks().getValue("/m/a.flac")
        assertEquals("New", a.title)
        assertEquals(200, a.mtimeSec)
        assertEquals(id, a.id)
        assertEquals(2000, tracks().getValue("/m/b.flac").sizeBytes)
    }

    @Test
    fun missingFilesDeleted() = runBlocking {
        discovered = listOf(file("/m/a.flac"), file("/m/b.flac"))
        scanner().scan(force = true)

        discovered = listOf(file("/m/a.flac"))
        scanner().scan(force = true)

        assertEquals(setOf("/m/a.flac"), tracks().keys)
    }

    @Test
    fun unlistedFilesOnAbsentOrUnmountedVolumesKeepTheirRows() = runBlocking {
        val repository = PlaylistRepository(db.playlistDao())
        discovered = listOf(file("/m/a.flac", mediaStoreId = 1), file("/sd/b.flac", mediaStoreId = 2))
        generations = mapOf("external_primary" to 1L, "sd" to 1L)
        scanner().scan(force = true)
        val playlist = repository.create("Mix", listOf(tracks().getValue("/sd/b.flac").id))
        val bId = tracks().getValue("/sd/b.flac").id

        // The volume was ejected: it left the volume names, so its files are not listed.
        discovered = listOf(file("/m/a.flac", mediaStoreId = 1))
        generations = mapOf("external_primary" to 2L)
        scanner().scan(force = true)
        assertEquals(setOf("/m/a.flac", "/sd/b.flac"), tracks().keys)
        assertEquals(listOf(bId), repository.tracks(playlist).first().map { it.id })

        // The volume is listed but not mounted.
        generations = mapOf("external_primary" to 3L, "sd" to 3L)
        mountedVolumes = setOf("external_primary")
        scanner().scan(force = true)
        assertEquals(setOf("/m/a.flac", "/sd/b.flac"), tracks().keys)

        // The volume is mounted and listed, but the file is still on disk: MediaStore only misses it.
        mountedVolumes = setOf("external_primary", "sd")
        onDisk += "/sd/b.flac"
        scanner().scan(force = true)
        assertEquals(setOf("/m/a.flac", "/sd/b.flac"), tracks().keys)

        // The volume is mounted and listed and the file is gone.
        onDisk.clear()
        scanner().scan(force = true)
        assertEquals(setOf("/m/a.flac"), tracks().keys)
        assertEquals(emptyList<Long>(), repository.tracks(playlist).first().map { it.id })
    }

    @Test
    fun noAnswerFromTheSourceChangesNothing() = runBlocking {
        discovered = listOf(file("/m/a.flac"), file("/m/b.flac"))
        scanner().scan(force = true)
        val before = tracks()
        val storedGenerations = settings.mediaGenerations()

        discovered = null
        generations = mapOf("external_primary" to 2L)
        reads.clear()
        scanner().scan(force = true)
        scanner().rereadLegacyRows()

        assertEquals(before, tracks())
        assertEquals(storedGenerations, settings.mediaGenerations())
        assertEquals(0, reads.size)
    }

    @Test
    fun unchangedGenerationSkipsScan() = runBlocking {
        discovered = listOf(file("/m/a.flac"))
        scanner().scanIfChanged()
        assertEquals(setOf("/m/a.flac"), tracks().keys)
        assertEquals(generations, settings.mediaGenerations())

        discovered = listOf(file("/m/a.flac"), file("/m/b.flac"))
        queries = 0
        scanner().scanIfChanged()
        assertEquals(0, queries)
        assertEquals(setOf("/m/a.flac"), tracks().keys)

        // A forced scan ignores the generation.
        scanner().scan(force = true)
        assertEquals(setOf("/m/a.flac", "/m/b.flac"), tracks().keys)

        discovered = listOf(file("/m/a.flac"))
        generations = mapOf("external_primary" to 2L)
        scanner().scanIfChanged()
        assertEquals(setOf("/m/a.flac"), tracks().keys)
        assertEquals(generations, settings.mediaGenerations())
    }

    @Test
    fun unreadableSourceChangesNothing() = runBlocking {
        discovered = listOf(file("/m/a.flac"), file("/m/b.flac"))
        tagsByPath["/m/a.flac"] = tag(legacyEncoding = "windows-1252")
        scanner().scan(force = true)
        val before = tracks()
        val storedGenerations = settings.mediaGenerations()

        // Without permission MediaStore lists nothing and the generation moved.
        canRead = false
        discovered = emptyList()
        generations = mapOf("external_primary" to 2L)
        queries = 0
        reads.clear()
        scanner().scanIfChanged()
        scanner().scan(force = true)
        scanner().rereadLegacyRows()

        assertEquals(before, tracks())
        assertEquals(storedGenerations, settings.mediaGenerations())
        assertEquals(0, queries)
        assertEquals(0, reads.size)
    }

    @Test
    fun unavailableGenerationsNeverSkipScan() = runBlocking {
        generations = emptyMap()
        discovered = listOf(file("/m/a.flac"))
        scanner().scanIfChanged()
        discovered = listOf(file("/m/a.flac"), file("/m/b.flac"))
        scanner().scanIfChanged()
        assertEquals(setOf("/m/a.flac", "/m/b.flac"), tracks().keys)
    }

    @Test
    fun forcedScanDoesNotRereadUnchangedFiles() = runBlocking {
        discovered = listOf(file("/m/a.flac"))
        scanner().scan(force = true)
        reads.clear()
        scanner().scan(force = true)
        assertEquals(0, reads.size)
    }

    @Test
    fun tagFailureStoresFileNameTitle() = runBlocking {
        discovered = listOf(file("/m/Some Song.v2.flac", durationMs = 7000), file("/m/blank.mp3"))
        tagsByPath["/m/Some Song.v2.flac"] = null
        tagsByPath["/m/blank.mp3"] = tag(title = "  ")
        scanner().scan(force = true)

        val failed = tracks().getValue("/m/Some Song.v2.flac")
        assertEquals("Some Song.v2", failed.title)
        assertEquals(7000, failed.durationMs)
        assertNull(failed.artist)
        assertNull(failed.legacyEncoding)
        assertEquals(1000, failed.sizeBytes)
        assertEquals("blank", tracks().getValue("/m/blank.mp3").title)

        // The failed file is stored with its key, so it is not read again.
        reads.clear()
        scanner().scan(force = true)
        assertEquals(0, reads.size)
    }

    @Test
    fun fillsKeysLikeTheDao() = runBlocking {
        val withArtist = "/m/Disc/a.flac"
        val blankArtist = "/m/Disc/b.flac"
        discovered = listOf(file(withArtist), file(blankArtist))
        tagsByPath[withArtist] = tag(artist = "Band", album = "Album", albumArtist = "Various")
        tagsByPath[blankArtist] = tag(artist = "Solo", album = "Album", albumArtist = " ")
        scanner().scan(force = true)

        val a = tracks().getValue(withArtist)
        assertEquals(PathKey.of(withArtist), a.pathKey)
        assertEquals(albumKey("Various", "Album", withArtist), a.albumKey)
        assertEquals(artistKey("Various", "Band"), a.artistKey)
        assertEquals(4000, a.durationMs)

        val b = tracks().getValue(blankArtist)
        assertNull(b.albumArtist)
        assertEquals(albumKey(null, "Album", blankArtist), b.albumKey)
        assertEquals(artistKey(null, "Solo"), b.artistKey)
    }

    @Test
    fun passesTheResolvedHintToTheReader() = runBlocking {
        settings.setCharsetHint(CharsetHint.JAPANESE)
        discovered = listOf(file("/m/a.flac"))
        scanner().scan(force = true)
        assertEquals(listOf("/m/a.flac" to "jp"), reads.toList())
    }

    @Test
    fun hintChangeRereadsLegacyRowsOnly() = runBlocking {
        val legacy = "/m/legacy.mp3"
        val broken = "/m/broken.mp3"
        val plain = "/m/plain.mp3"
        val missingTag = "/m/missing.mp3"
        discovered = listOf(file(legacy), file(broken), file(plain), file(missingTag))
        tagsByPath[legacy] = tag(title = "Ïðèâåò", legacyEncoding = "windows-1252")
        tagsByPath[broken] = tag(title = "Bad�Text")
        tagsByPath[plain] = tag(title = "Fine")
        tagsByPath[missingTag] = null
        scanner().scan(force = true)

        settings.setCharsetHint(CharsetHint.CYRILLIC)
        tagsByPath[legacy] = tag(title = "Привет", legacyEncoding = "windows-1251")
        tagsByPath[broken] = tag(title = "Fixed")
        tagsByPath[plain] = tag(title = "Changed")
        reads.clear()
        scanner().rereadLegacyRows()

        assertEquals(setOf(legacy, broken), reads.map { it.first }.toSet())
        assertEquals(setOf("ru"), reads.map { it.second }.toSet())
        assertEquals("Привет", tracks().getValue(legacy).title)
        assertEquals("Fixed", tracks().getValue(broken).title)
        assertEquals("Fine", tracks().getValue(plain).title)
    }
}
