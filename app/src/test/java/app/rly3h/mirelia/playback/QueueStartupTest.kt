package app.rly3h.mirelia.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.FakeEngineApi
import app.rly3h.mirelia.engine.VirtualScheduler
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.settings.SettingsStore
import app.rly3h.mirelia.ui.testTrack
import java.util.concurrent.Executor
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class QueueStartupTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dataStoreScope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: MireliaDatabase
    private lateinit var persistence: QueuePersistence
    private lateinit var startup: QueueStartup

    private val scheduler = VirtualScheduler()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val player = EnginePlayer(
        engineFactory = { listener ->
            AudioEngine(FakeEngineApi(), scheduler, { scheduler.nowMs }, Executor { mainHandler.post(it) }, listener)
        },
        clock = { scheduler.nowMs },
        random = Random(1),
    )

    private val a = "/m/a.flac"
    private val b = "/m/b.flac"
    private val c = "/m/c.flac"

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MireliaDatabase::class.java,
        ).allowMainThreadQueries().build()
        val settings = SettingsStore(
            PreferenceDataStoreFactory.create(
                scope = dataStoreScope,
                produceFile = { folder.newFile("settings.preferences_pb").also { it.delete() } },
            ),
        )
        persistence = QueuePersistence(db.savedQueueDao(), settings)
        startup = QueueStartup(persistence, RoomTrackResolver(db.trackDao()))
        runBlocking { db.trackDao().upsertAll(listOf(a, b, c).map { testTrack(it, "Title ${it.last()}", "Artist") }) }
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = startup.onEvents(player, events)
        })
    }

    @After
    fun tearDown() {
        db.close()
        dataStoreScope.cancel()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun item(path: String) = MediaItem.Builder().setMediaId(path).build()

    private fun saveQueue(paths: List<String>, index: Int, shuffle: Boolean = false, repeat: RepeatMode = RepeatMode.OFF) =
        runBlocking { persistence.save(QueueSnapshot(paths, index, 4_000, shuffle, repeat)) }

    private fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }

    @Test
    fun savedQueueAndModesArePutIntoAnEmptyPlayer() = runBlocking {
        saveQueue(listOf(a, b, c), 1, shuffle = true, repeat = RepeatMode.ALL)

        assertFalse(startup.restoreInto(player))
        idle()

        assertEquals(listOf(a, b, c), ids())
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        assertNotNull(startup.snapshotToSave(player))
    }

    @Test
    fun aQueueSetBeforeTheLoadFinishedKeepsItsModes() = runBlocking {
        saveQueue(listOf(a, b), 0, shuffle = true, repeat = RepeatMode.ALL)
        // A controller's request has been taken, but its items are not in the player yet.
        startup.onControllerQueueRequest()

        assertTrue(startup.restoreInto(player))
        idle()

        assertEquals(0, player.mediaItemCount)
        assertFalse(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
    }

    @Test
    fun aModeChosenBeforeTheLoadFinishedIsKept() = runBlocking {
        saveQueue(listOf(a, b), 0, shuffle = false, repeat = RepeatMode.ALL)
        player.shuffleModeEnabled = true
        idle()

        assertTrue(startup.restoreInto(player))
        idle()

        assertEquals(0, player.mediaItemCount)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
    }

    @Test
    fun aQueueStartedBeforeTheLoadFinishedIsReportedForSaving() = runBlocking {
        saveQueue(listOf(a), 0)
        player.setMediaItems(listOf(item(b), item(c)), 0, 0)
        idle()

        assertTrue(startup.restoreInto(player))

        assertEquals(listOf(b, c), ids())
        assertEquals(listOf(b, c), startup.snapshotToSave(player)!!.paths)
    }

    @Test
    fun resumeAfterTheStartUpLoadReturnsThePlayersItems() = runBlocking {
        saveQueue(listOf(a, b, c), 2)
        startup.restoreInto(player)
        idle()
        // The saved queue changes on disk after the load; the player's queue is what resumes.
        saveQueue(listOf(c), 0)

        val items = startup.resume(player, isForPlayback = true)

        assertEquals(listOf(a, b, c), items.mediaItems.map { it.mediaId })
        assertEquals(2, items.startIndex)
    }

    @Test
    fun resumeOnAnEmptyPlayerReadsTheLatestSave() = runBlocking {
        saveQueue(listOf(a, b), 0)
        startup.restoreInto(player)
        idle()
        player.clearMediaItems()
        idle()
        saveQueue(listOf(c, b), 1, shuffle = true)

        val items = startup.resume(player, isForPlayback = true)

        assertEquals(listOf(c, b), items.mediaItems.map { it.mediaId })
        assertEquals(1, items.startIndex)
        assertTrue(player.shuffleModeEnabled)
    }

    @Test
    fun resumeAppliesModesOnlyForPlayback() = runBlocking {
        saveQueue(listOf(a, b), 0, shuffle = true, repeat = RepeatMode.ONE)
        startup.onControllerQueueRequest()
        startup.restoreInto(player)

        startup.resume(player, isForPlayback = false)
        assertFalse(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)

        startup.resume(player, isForPlayback = true)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
    }

    @Test
    fun anEmptyPlayerIsNotSavedUntilItHeldItems() = runBlocking {
        // Nothing could be restored, as when the read failed.
        assertNull(startup.snapshotToSave(player))
        startup.restoreInto(player)
        idle()
        assertNull(startup.snapshotToSave(player))

        player.setMediaItems(listOf(item(a)), 0, 0)
        idle()
        assertEquals(listOf(a), startup.snapshotToSave(player)!!.paths)

        // Once it has held items, clearing the queue is a change to save.
        player.clearMediaItems()
        idle()
        assertEquals(emptyList<String>(), startup.snapshotToSave(player)!!.paths)
    }

    @Test
    fun nothingIsSavedBeforeTheQueueIsSettled() {
        player.setMediaItems(listOf(item(a)), 0, 0)
        idle()

        assertNull(startup.snapshotToSave(player))
    }
}
