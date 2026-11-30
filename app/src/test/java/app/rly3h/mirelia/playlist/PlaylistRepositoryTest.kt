package app.rly3h.mirelia.playlist

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.ui.testTrack
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaylistRepositoryTest {
    private lateinit var db: MireliaDatabase
    private lateinit var repository: PlaylistRepository
    private var clock = 100L

    @Before
    fun open() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MireliaDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = PlaylistRepository(db.playlistDao()) { clock++ }
    }

    @After
    fun close() = db.close()

    /** Inserts tracks named after their letter and returns their ids by letter. */
    private fun insertTracks(vararg names: String): Map<String, Long> = runBlocking {
        db.trackDao().upsertAll(names.map { testTrack("/m/$it.flac", it) })
        db.trackDao().byPaths(names.map { "/m/$it.flac" }).associate { it.title to it.id }
    }

    private suspend fun titles(playlistId: Long) = repository.tracks(playlistId).first().map { it.title }

    private fun storedPositions(playlistId: Long): List<Int> =
        db.openHelper.writableDatabase
            .query("SELECT position FROM playlist_entries WHERE playlistId = $playlistId ORDER BY position")
            .use { c -> generateSequence { if (c.moveToNext()) c.getInt(0) else null }.toList() }

    @Test
    fun createAddAndReadInOrder() = runBlocking {
        val ids = insertTracks("a", "b", "c", "d")

        val id = repository.create("  Mix ", listOf(ids.getValue("c"), ids.getValue("a")))
        repository.addTracks(id, listOf(ids.getValue("d"), ids.getValue("b")))

        assertEquals(listOf("c", "a", "d", "b"), titles(id))
        assertEquals(listOf(0, 1, 2, 3), storedPositions(id))
        assertEquals(listOf(PlaylistItem(id, "Mix", 4)), repository.playlists.first())
        assertEquals(ids.getValue("c"), repository.tracks(id).first().first().id)
        // An empty playlist is listed with a count of zero.
        val empty = repository.create("Empty")
        assertEquals(0, repository.playlist(empty).first()?.trackCount)
    }

    @Test
    fun moveRewritesPositions() = runBlocking {
        val ids = insertTracks("a", "b", "c", "d")
        val id = repository.create("Mix", listOf("a", "b", "c", "d").map(ids::getValue))

        repository.move(id, from = 0, to = 2)
        assertEquals(listOf("b", "c", "a", "d"), titles(id))

        repository.move(id, from = 3, to = 1)
        assertEquals(listOf("b", "d", "c", "a"), titles(id))
        assertEquals(listOf(0, 1, 2, 3), storedPositions(id))

        // An index out of range changes nothing.
        repository.move(id, from = 0, to = 4)
        repository.move(id, from = -1, to = 0)
        assertEquals(listOf("b", "d", "c", "a"), titles(id))
    }

    @Test
    fun removeCompactsPositions() = runBlocking {
        val ids = insertTracks("a", "b", "c")
        val id = repository.create("Mix", listOf("a", "b", "c").map(ids::getValue))

        repository.removeAt(id, 1)

        assertEquals(listOf("a", "c"), titles(id))
        assertEquals(listOf(0, 1), storedPositions(id))
        repository.removeAt(id, 5)
        assertEquals(listOf("a", "c"), titles(id))
    }

    @Test
    fun removeAfterTrackDeletionCountsEntriesNotStoredPositions() = runBlocking {
        val ids = insertTracks("a", "b", "c")
        val id = repository.create("Mix", listOf("a", "b", "c").map(ids::getValue))
        // The cascade leaves a gap: stored positions are now 1 and 2.
        db.trackDao().deleteByPaths(listOf("/m/a.flac"))
        assertEquals(listOf("b", "c"), titles(id))

        repository.removeAt(id, 0)

        assertEquals(listOf("c"), titles(id))
        assertEquals(listOf(0), storedPositions(id))
    }

    @Test
    fun duplicateTracksAllowed() = runBlocking {
        val ids = insertTracks("a", "b")
        val a = ids.getValue("a")
        val id = repository.create("Mix", listOf(a, a))

        repository.addTracks(id, listOf(a, ids.getValue("b")))
        assertEquals(listOf("a", "a", "a", "b"), titles(id))

        repository.removeAt(id, 1)
        assertEquals(listOf("a", "a", "b"), titles(id))
        assertEquals(3, repository.playlist(id).first()?.trackCount)
    }

    @Test
    fun renameAndDelete() = runBlocking {
        val ids = insertTracks("a")
        val first = repository.create("beta", listOf(ids.getValue("a")))
        val second = repository.create("Alpha")
        assertEquals(listOf("Alpha", "beta"), repository.playlists.first().map { it.name })

        repository.rename(first, " Aardvark ")
        assertEquals(listOf("Aardvark", "Alpha"), repository.playlists.first().map { it.name })
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.rename(first, "  ") } }

        repository.delete(first)
        assertEquals(listOf(second), repository.playlists.first().map { it.id })
        assertEquals(null, repository.playlist(first).first())
        assertEquals(emptyList<String>(), titles(first))
        // Deleting a playlist leaves the tracks in the library.
        assertEquals(1, db.trackDao().songs().first().size)
    }

    @Test
    fun addingMissingTracksOrToMissingPlaylistIsIgnored() = runBlocking {
        val ids = insertTracks("a", "b")
        val id = repository.create("Mix")
        db.trackDao().deleteByPaths(listOf("/m/b.flac"))

        repository.addTracks(id, listOf(ids.getValue("b"), ids.getValue("a"), 9999))
        repository.addTracks(id + 1, listOf(ids.getValue("a")))
        val created = repository.create("Other", listOf(9999, ids.getValue("a")))

        assertEquals(listOf("a"), titles(id))
        assertEquals(listOf("a"), titles(created))
        assertEquals(listOf(id, created), repository.playlists.first().map { it.id }.sorted())
    }

    @Test
    fun editsUpdateTheTimestamp() = runBlocking {
        val ids = insertTracks("a")
        val id = repository.create("Mix")

        repository.addTracks(id, listOf(ids.getValue("a")))

        val updated = db.openHelper.writableDatabase
            .query("SELECT createdAtMs, updatedAtMs FROM playlists WHERE id = $id")
            .use { c -> c.moveToFirst(); c.getLong(0) to c.getLong(1) }
        assertEquals(100L to 101L, updated)
    }
}
