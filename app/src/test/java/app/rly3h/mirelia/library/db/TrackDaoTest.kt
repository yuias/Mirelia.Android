package app.rly3h.mirelia.library.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.PathKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrackDaoTest {
    private lateinit var db: MireliaDatabase
    private lateinit var dao: TrackDao

    @Before
    fun open() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MireliaDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = db.trackDao()
    }

    @After
    fun close() = db.close()

    private fun track(
        path: String,
        title: String = "Title",
        artist: String? = null,
        album: String? = null,
        albumArtist: String? = null,
        trackNumber: Int? = null,
        hasArtwork: Boolean = false,
        mtimeSec: Long = 1,
    ) = TrackEntity(
        mediaStoreId = 1,
        path = path,
        pathKey = PathKey.of(path),
        sizeBytes = 100,
        mtimeSec = mtimeSec,
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        genre = null,
        year = null,
        trackNumber = trackNumber,
        discNumber = null,
        durationMs = 1000,
        sampleRate = 44100,
        channels = 2,
        bitDepth = 16,
        hasArtwork = hasArtwork,
        legacyEncoding = null,
        albumKey = albumKey(albumArtist, album, path),
        artistKey = artistKey(albumArtist, artist),
    )

    @Test
    fun upsertSamePathKeepsId() = runBlocking {
        dao.upsertAll(listOf(track("/m/a.flac", title = "Old"), track("/m/b.flac")))
        val before = dao.byPaths(listOf("/m/a.flac", "/m/b.flac")).associateBy { it.path }

        dao.upsertAll(listOf(track("/m/a.flac", title = "New", mtimeSec = 2), track("/m/c.flac")))

        val after = dao.byPaths(listOf("/m/a.flac", "/m/b.flac", "/m/c.flac")).associateBy { it.path }
        assertEquals(before.getValue("/m/a.flac").id, after.getValue("/m/a.flac").id)
        assertEquals("New", after.getValue("/m/a.flac").title)
        assertEquals(before.getValue("/m/b.flac"), after.getValue("/m/b.flac"))
        assertEquals(3, dao.songs().first().size)
        assertEquals(
            listOf(FileKeyRow("/m/a.flac", 2, 100), FileKeyRow("/m/b.flac", 1, 100), FileKeyRow("/m/c.flac", 1, 100)),
            dao.fileKeys().sortedBy { it.path },
        )
    }

    @Test
    fun albumWithoutAlbumArtistGroupsByFolder() = runBlocking {
        dao.upsertAll(
            listOf(
                track("/m/Comp/1.flac", artist = "A", album = "Hits", trackNumber = 1),
                track("/m/comp/2.flac", artist = "B", album = "hits", trackNumber = 2, hasArtwork = true),
                track("/m/Other/1.flac", artist = "A", album = "Hits", trackNumber = 1),
            ),
        )

        val albums = dao.albums().first()
        assertEquals(2, albums.size)
        val comp = albums.single { it.trackCount == 2 }
        assertEquals("dir:/m/comp\u0000hits", comp.albumKey)
        assertEquals("/m/comp/2.flac", comp.artworkPath)
        assertEquals(listOf("/m/Comp/1.flac", "/m/comp/2.flac"), dao.albumTracks(comp.albumKey).first().map { it.path })
        assertNull(albums.single { it.trackCount == 1 }.artworkPath)
    }

    @Test
    fun albumArtistGroupsAcrossFolders() = runBlocking {
        dao.upsertAll(
            listOf(
                track("/m/cd1/1.flac", artist = "A", album = "Box", albumArtist = "Various", trackNumber = 1),
                track("/m/cd2/1.flac", artist = "B", album = "Box", albumArtist = "VARIOUS", trackNumber = 1),
                track("/m/x/1.flac", artist = "Various", album = "Solo"),
            ),
        )

        val albums = dao.albums().first()
        assertEquals(listOf("Box", "Solo"), albums.map { it.album })
        assertEquals(2, albums.first().trackCount)

        val artists = dao.artists().first()
        assertEquals(1, artists.size)
        assertEquals(ArtistRow("various", "Various", 2, 3), artists.single())
        assertEquals(listOf("Box", "Solo"), dao.artistAlbums("various").first().map { it.album })
        assertEquals(3, dao.artistTracks("various").first().size)
    }

    @Test
    fun deletingTrackCascadesPlaylistEntries() = runBlocking {
        dao.upsertAll(listOf(track("/m/a.flac"), track("/m/b.flac")))
        val (a, b) = dao.byPaths(listOf("/m/a.flac", "/m/b.flac")).sortedBy { it.path }
        val sql = db.openHelper.writableDatabase
        sql.execSQL("INSERT INTO playlists (id, name, createdAtMs, updatedAtMs) VALUES (1, 'p', 0, 0)")
        sql.execSQL("INSERT INTO playlist_entries (playlistId, position, trackId) VALUES (1, 0, ${a.id}), (1, 1, ${b.id})")

        dao.deleteByPaths(listOf("/m/a.flac"))

        fun entries() = sql.query("SELECT trackId FROM playlist_entries ORDER BY position").use { c ->
            generateSequence { if (c.moveToNext()) c.getLong(0) else null }.toList()
        }
        assertEquals(listOf(b.id), entries())
        assertEquals(listOf("/m/b.flac"), dao.songs().first().map { it.path })
    }

    @Test
    fun pathKeyIndexMapsNormalizedKeys() = runBlocking {
        dao.upsertAll(listOf(track("/Storage/Music/Ä.flac"), track("/storage/music/b.flac")))

        val index = dao.pathKeyIndex()
        assertEquals(
            mapOf(
                PathKey.of("/storage/music/Ä.flac") to "/Storage/Music/Ä.flac",
                "/storage/music/b.flac" to "/storage/music/b.flac",
            ),
            index,
        )
    }
}
