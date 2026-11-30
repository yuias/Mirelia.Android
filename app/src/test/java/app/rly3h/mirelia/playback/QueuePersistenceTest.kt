package app.rly3h.mirelia.playback

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.media3.common.C
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.library.db.SavedQueueDao
import app.rly3h.mirelia.library.db.SavedQueueEntity
import app.rly3h.mirelia.settings.SavedQueueState
import app.rly3h.mirelia.settings.SettingsStore
import app.rly3h.mirelia.ui.testTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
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

@RunWith(RobolectricTestRunner::class)
class QueuePersistenceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dataStoreScope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: MireliaDatabase
    private lateinit var dao: SavedQueueDao
    private lateinit var settings: SettingsStore
    private lateinit var persistence: QueuePersistence
    private lateinit var resolver: RoomTrackResolver

    private val a = "/m/a.flac"
    private val b = "/m/b.flac"
    private val c = "/m/c.flac"
    private val gone = "/m/gone.flac"

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MireliaDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = db.savedQueueDao()
        settings = SettingsStore(
            PreferenceDataStoreFactory.create(
                scope = dataStoreScope,
                produceFile = { folder.newFile("settings.preferences_pb").also { it.delete() } },
            ),
        )
        persistence = QueuePersistence(dao, settings)
        resolver = RoomTrackResolver(db.trackDao())
        runBlocking {
            db.trackDao().upsertAll(listOf(a, b, c).map { testTrack(it, "Title ${it.substringAfterLast('/')}", "Artist") })
        }
    }

    @After
    fun tearDown() {
        db.close()
        dataStoreScope.cancel()
    }

    private fun snapshot(paths: List<String>, index: Int, positionMs: Long) =
        QueueSnapshot(paths, index, positionMs, shuffle = false, repeat = RepeatMode.OFF)

    @Test
    fun saveAndRestoreRoundTrip() = runBlocking {
        persistence.save(QueueSnapshot(listOf(c, a, b, a), 2, 123_456, shuffle = true, repeat = RepeatMode.ALL))

        val restored = persistence.restore(resolver)!!

        // Entries keep their order and repeats, and carry the library's metadata.
        assertEquals(listOf(c, a, b, a), restored.items.mediaItems.map { it.mediaId })
        assertEquals("Title b.flac", restored.items.mediaItems[2].mediaMetadata.title.toString())
        assertEquals(2, restored.items.startIndex)
        assertEquals(123_456L, restored.items.startPositionMs)
        assertEquals(true, restored.shuffle)
        assertEquals(RepeatMode.ALL, restored.repeat)

        // A later save replaces the earlier one.
        persistence.save(snapshot(listOf(b), 0, 0))
        assertEquals(listOf(b), persistence.restore(resolver)!!.items.mediaItems.map { it.mediaId })
    }

    @Test
    fun missingTracksDroppedAndIndexAdjusted() = runBlocking {
        // The start entry stays: the index moves past the dropped entry before it.
        persistence.save(snapshot(listOf(a, gone, b, c), 2, 9_000))
        persistence.restore(resolver)!!.items.let {
            assertEquals(listOf(a, b, c), it.mediaItems.map { item -> item.mediaId })
            assertEquals(1, it.startIndex)
            assertEquals(9_000L, it.startPositionMs)
        }

        // The start entry is gone: the next one starts from its beginning.
        persistence.save(snapshot(listOf(a, gone, b), 1, 9_000))
        persistence.restore(resolver)!!.items.let {
            assertEquals(listOf(a, b), it.mediaItems.map { item -> item.mediaId })
            assertEquals(1, it.startIndex)
            assertEquals(C.TIME_UNSET, it.startPositionMs)
        }

        // Nothing is left of the queue.
        persistence.save(snapshot(listOf(gone), 0, 0))
        assertNull(persistence.restore(resolver))
    }

    @Test
    fun emptyQueueClearsSavedState() = runBlocking {
        assertNull(persistence.restore(resolver))

        persistence.save(snapshot(listOf(a, b), 1, 5_000))
        assertEquals(listOf(a, b), dao.paths())
        assertEquals(1, settings.savedQueueState()!!.index)

        persistence.save(snapshot(emptyList(), -1, 0))

        assertEquals(emptyList<String>(), dao.paths())
        assertNull(settings.savedQueueState())
        assertNull(persistence.restore(resolver))
    }

    @Test
    fun staleStateIsClampedToTheSavedPaths() = runBlocking {
        persistence.save(snapshot(listOf(a, b), 1, 5_000))
        // A later save that was cut short after writing fewer paths.
        dao.replace(listOf(a))

        val items = persistence.restore(resolver)!!.items

        assertEquals(listOf(a), items.mediaItems.map { it.mediaId })
        assertEquals(0, items.startIndex)
    }

    // Counts the writes of the path table, which a Room dao would hide.
    private class CountingDao : SavedQueueDao() {
        var stored = emptyList<String>()
        var replaces = 0
        var failNext = false

        override suspend fun paths() = stored

        override suspend fun clear() = Unit

        override suspend fun insertAll(rows: List<SavedQueueEntity>) = Unit

        override suspend fun replace(paths: List<String>) {
            if (failNext) {
                failNext = false
                throw IllegalStateException("Write failed")
            }
            replaces++
            stored = paths
        }
    }

    @Test
    fun pathsAreRewrittenOnlyWhenTheListChanges() = runBlocking {
        val counting = CountingDao()
        val persistence = QueuePersistence(counting, settings)

        persistence.save(snapshot(listOf(a, b, c), 0, 0))
        assertEquals(1, counting.replaces)

        // A new current entry, position or mode is state only.
        persistence.save(QueueSnapshot(listOf(a, b, c), 2, 7_000, shuffle = true, repeat = RepeatMode.ONE))
        assertEquals(1, counting.replaces)
        settings.savedQueueState()!!.let {
            assertEquals(2, it.index)
            assertEquals(7_000L, it.positionMs)
            assertEquals(true, it.shuffle)
            assertEquals("ONE", it.repeat)
        }

        persistence.save(snapshot(listOf(a, c, b), 0, 0))
        assertEquals(2, counting.replaces)
        assertEquals(listOf(a, c, b), counting.stored)

        persistence.save(snapshot(emptyList(), -1, 0))
        persistence.save(snapshot(emptyList(), -1, 0))
        assertEquals(3, counting.replaces)

        // A write that failed is tried again, not taken for done.
        counting.failNext = true
        runCatching { persistence.save(snapshot(listOf(a), 0, 0)) }
        persistence.save(snapshot(listOf(a), 0, 0))
        assertEquals(listOf(a), counting.stored)
    }

    @Test
    fun restoredPathsAreNotWrittenAgain() = runBlocking {
        val counting = CountingDao().apply { stored = listOf(a, b) }
        settings.setSavedQueueState(SavedQueueState(1, 0, shuffle = false, repeat = "OFF"))
        val persistence = QueuePersistence(counting, settings)

        persistence.restore(resolver)
        persistence.save(snapshot(listOf(a, b), 0, 500))

        assertEquals(0, counting.replaces)
        assertEquals(0, settings.savedQueueState()!!.index)
    }
}
