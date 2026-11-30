package app.rly3h.mirelia.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.library.db.TrackEntity
import app.rly3h.mirelia.library.db.albumKey
import app.rly3h.mirelia.library.db.artistKey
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
class LibraryRepositoryTest {
    private lateinit var db: MireliaDatabase
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MireliaDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = LibraryRepository(db.trackDao())
        runBlocking {
            db.trackDao().upsertAll(
                listOf(
                    track("/m/x/1.flac", "One", "Band", "Album X", 1, hasArtwork = false),
                    track("/m/x/2.flac", "Two", "Band", "Album X", 2, hasArtwork = true),
                    track("/m/y/1.flac", "Solo", "Other", "Album Y", 1, hasArtwork = false),
                ),
            )
        }
    }

    @After
    fun tearDown() = db.close()

    private fun track(path: String, title: String, artist: String, album: String, number: Int, hasArtwork: Boolean) =
        TrackEntity(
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
            trackNumber = number,
            discNumber = null,
            durationMs = 1000,
            sampleRate = 44100,
            channels = 2,
            bitDepth = 16,
            hasArtwork = hasArtwork,
            legacyEncoding = null,
            albumKey = albumKey(null, album, path),
            artistKey = artistKey(null, artist),
        )

    @Test
    fun songsCarryArtworkPathOnlyWhenTheFileHasArtwork() = runBlocking {
        val songs = repository.songs.first().associateBy { it.path }

        assertEquals(3, songs.size)
        assertNull(songs.getValue("/m/x/1.flac").artworkPath)
        assertEquals("/m/x/2.flac", songs.getValue("/m/x/2.flac").artworkPath)
    }

    @Test
    fun albumUsesArtworkOfItsFirstTrackWithArtwork() = runBlocking {
        val albums = repository.albums.first().associateBy { it.title }

        assertEquals("/m/x/2.flac", albums.getValue("Album X").artworkPath)
        assertEquals(2, albums.getValue("Album X").trackCount)
        assertNull(albums.getValue("Album Y").artworkPath)
    }

    @Test
    fun albumTracksAndArtistContentAreScopedToTheKey() = runBlocking {
        val albumX = repository.albums.first().first { it.title == "Album X" }
        assertEquals(listOf("One", "Two"), repository.albumTracks(albumX.albumKey).first().map { it.title })

        val band = repository.artists.first().first { it.name == "Band" }
        assertEquals(1, band.albumCount)
        assertEquals(2, band.trackCount)
        assertEquals(listOf("Album X"), repository.artistAlbums(band.artistKey).first().map { it.title })
        assertEquals(listOf("One", "Two"), repository.artistTracks(band.artistKey).first().map { it.title })
    }
}
