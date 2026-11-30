package app.rly3h.mirelia.playback

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.PathKey
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.library.db.TrackDao
import app.rly3h.mirelia.library.db.TrackEntity
import app.rly3h.mirelia.library.db.albumKey
import app.rly3h.mirelia.library.db.artistKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomTrackResolverTest {
    private lateinit var db: MireliaDatabase
    private lateinit var dao: TrackDao
    private lateinit var resolver: RoomTrackResolver

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MireliaDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = db.trackDao()
        resolver = RoomTrackResolver(dao)
        runBlocking {
            dao.upsertAll(
                listOf(
                    track("/m/a.flac", title = "Alpha", artist = "Artist", album = "Album", trackNumber = 3, durationMs = 245_000),
                    track("/m/b.mp3", title = "Beta", artist = " ", album = null, trackNumber = null, durationMs = 0),
                ),
            )
        }
    }

    @After
    fun tearDown() = db.close()

    private fun track(
        path: String,
        title: String,
        artist: String?,
        album: String?,
        trackNumber: Int?,
        durationMs: Long,
    ) = TrackEntity(
        mediaStoreId = 1,
        path = path,
        pathKey = PathKey.of(path),
        sizeBytes = 100,
        mtimeSec = 1,
        title = title,
        artist = artist,
        album = album,
        albumArtist = null,
        genre = null,
        year = null,
        trackNumber = trackNumber,
        discNumber = null,
        durationMs = durationMs,
        sampleRate = 44100,
        channels = 2,
        bitDepth = 16,
        hasArtwork = false,
        legacyEncoding = null,
        albumKey = albumKey(null, album, path),
        artistKey = artistKey(null, artist),
    )

    private fun resolveIds(vararg ids: String) = runBlocking { resolver.resolve(ids.toList()) }.map { it.mediaId }

    @Test
    fun resolvesKnownPathsWithMetadata() {
        val items = runBlocking { resolver.resolve(listOf("/m/a.flac", "/m/b.mp3")) }

        assertEquals(listOf("/m/a.flac", "/m/b.mp3"), items.map { it.mediaId })
        val a = items[0].mediaMetadata
        assertEquals("Alpha", a.title.toString())
        assertEquals("Artist", a.artist.toString())
        assertEquals("Album", a.albumTitle.toString())
        assertEquals(245_000L, a.durationMs)
        assertEquals(3, a.trackNumber)
        // Blank tags and an unknown duration are left unset, not copied as empty values.
        val b = items[1].mediaMetadata
        assertEquals("Beta", b.title.toString())
        assertNull(b.artist)
        assertNull(b.albumTitle)
        assertNull(b.durationMs)
        assertNull(b.trackNumber)
    }

    @Test
    fun dropsUnknownPaths() {
        assertEquals(listOf("/m/a.flac"), resolveIds("/m/x.mp3", "/m/a.flac", "/other/b.mp3", ""))
        assertEquals(emptyList<String>(), resolveIds())
    }

    @Test
    fun orderAndRepeatsAreKept() {
        assertEquals(
            listOf("/m/b.mp3", "/m/a.flac", "/m/b.mp3"),
            resolveIds("/m/b.mp3", "/m/a.flac", "/m/b.mp3"),
        )
    }

    @Test
    fun pathKeyEquivalentVariantsAreDropped() {
        // These share a PathKey with a known path but are not the known path itself.
        assertEquals(listOf("/m/a.flac"), resolveIds("/m/a.flac", "/M/A.FLAC", "/m/sub/../a.flac", "/m//a.flac"))
    }

    @Test
    fun resolvesMoreIdsThanOneQueryChunkHolds() {
        val ids = List(1200) { if (it % 2 == 0) "/m/a.flac" else "/m/x$it.flac" }
        assertEquals(600, resolveIds(*ids.toTypedArray()).size)
    }
}
