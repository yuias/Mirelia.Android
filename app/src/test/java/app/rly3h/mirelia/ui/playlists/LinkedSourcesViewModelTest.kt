package app.rly3h.mirelia.ui.playlists

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.playlist.DocumentAccess
import app.rly3h.mirelia.playlist.FakeDocumentAccess
import app.rly3h.mirelia.playlist.LinkedSource
import app.rly3h.mirelia.playlist.M3uSources
import app.rly3h.mirelia.playlist.PlaylistRepository
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class LinkedSourcesViewModelTest {
    private val listUri = "content://example.documents/document/list.m3u8"
    private lateinit var db: MireliaDatabase
    private val fake = FakeDocumentAccess()
    private val gate = CountDownLatch(1)
    private val collector = CoroutineScope(Dispatchers.Unconfined)

    // The check of a source waits for the gate, as a provider that answers slowly does.
    private val slow = object : DocumentAccess by fake {
        override fun hasPermission(uri: String): Boolean {
            gate.await(5, TimeUnit.SECONDS)
            return fake.hasPermission(uri)
        }
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), MireliaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        gate.countDown()
        collector.cancel()
        db.close()
    }

    private fun awaitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun rowsAreListedBeforeTheirAvailabilityIsChecked() {
        val sources = M3uSources(
            slow, { _, _ -> "" }, db.m3uSourceDao(), db.trackDao(), PlaylistRepository(db.playlistDao()),
            remaps = { emptyList() }, hintTld = { null },
        )
        fake.addFile(listUri, "list.m3u8", ByteArray(0))
        runBlocking { sources.add(listUri, isTree = false) }
        // The grant is gone, so the finished check reports the source unavailable.
        fake.permissions.clear()
        val viewModel = LinkedSourcesViewModel(sources)
        val seen = mutableListOf<List<LinkedSource>>()
        collector.launch { viewModel.linked.collect { seen += it } }

        awaitUntil { seen.any { it.isNotEmpty() } }
        assertEquals(listOf("list.m3u8"), seen.last().map { it.displayName })
        assertTrue(seen.last().single().available)

        gate.countDown()
        awaitUntil { seen.last().singleOrNull()?.available == false }
    }
}
