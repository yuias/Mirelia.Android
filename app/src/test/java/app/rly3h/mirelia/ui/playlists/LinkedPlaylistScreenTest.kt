package app.rly3h.mirelia.ui.playlists

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.playlist.DocumentChild
import app.rly3h.mirelia.playlist.FakeDocumentAccess
import app.rly3h.mirelia.playlist.LinkedSource
import app.rly3h.mirelia.playlist.M3uSources
import app.rly3h.mirelia.playlist.PlaylistRepository
import app.rly3h.mirelia.ui.nav.LinkedPlaylist
import app.rly3h.mirelia.ui.testTrack
import app.rly3h.mirelia.ui.theme.MireliaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A tall screen, so every row is composed.
@Config(qualifiers = "w411dp-h1000dp")
@RunWith(RobolectricTestRunner::class)
class LinkedPlaylistScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val listUri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fmix.m3u8"

    private lateinit var db: MireliaDatabase
    private lateinit var access: FakeDocumentAccess
    private lateinit var repository: PlaylistRepository
    private lateinit var sources: M3uSources

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), MireliaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        access = FakeDocumentAccess()
        repository = PlaylistRepository(db.playlistDao())
        sources = M3uSources(
            access,
            { bytes, _ -> String(bytes) },
            db.m3uSourceDao(),
            db.trackDao(),
            repository,
            remaps = { emptyList() },
            hintTld = { null },
        )
        runBlocking {
            db.trackDao().upsertAll(
                listOf("One", "Two").map { testTrack("/storage/emulated/0/Music/$it.flac", it, "Artist") },
            )
        }
    }

    @After
    fun tearDown() = db.close()

    private fun string(id: Int) = compose.activity.getString(id)

    // Room and the IO dispatcher deliver on their own threads, which the Compose test clock does not
    // wait for, so this sleeps in real time between checks.
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + WAIT_MS * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "$what did not happen" }
            Thread.sleep(20)
            compose.waitForIdle()
        }
    }

    private fun waitForText(text: String) =
        waitFor("\"$text\" appearing") { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun link(content: String): Long {
        access.addFile(listUri, "mix.m3u8", content.toByteArray())
        return runBlocking { sources.add(listUri, isTree = false) }!!
    }

    private class Recorder {
        val played = mutableListOf<Triple<List<String>, Int, Boolean>>()
        val opened = mutableListOf<Long>()
        var backs = 0
    }

    private fun show(sourceId: Long, childUri: String? = null, recorder: Recorder = Recorder()): LinkedPlaylistViewModel {
        val viewModel = LinkedPlaylistViewModel(sourceId, childUri, sources)
        compose.setContent {
            val state by viewModel.state.collectAsState()
            LaunchedEffect(Unit) { viewModel.load() }
            MireliaTheme {
                LinkedPlaylistScreen(
                    LinkedPlaylist(sourceId, childUri),
                    state,
                    LinkedPlaylistActions(
                        onPlay = { paths, index, shuffle -> recorder.played += Triple(paths, index, shuffle) },
                        onBack = { recorder.backs++ },
                        onOpenChild = {},
                        onImport = { viewModel.import {} },
                        onDismissImported = viewModel::dismissImported,
                        onOpenPlaylist = { recorder.opened += it },
                        onRemove = { viewModel.remove { recorder.backs++ } },
                    ),
                )
            }
        }
        return viewModel
    }

    @Test
    fun showsResolvedTracks() {
        val recorder = Recorder()
        show(link("#EXTM3U\nTwo.flac\nOne.flac\nTwo.flac\n"), recorder = recorder)

        waitFor("three rows") { compose.onAllNodesWithText("Two").fetchSemanticsNodes().size == 2 }
        compose.onNodeWithText("mix").assertExists()
        compose.onNodeWithText("3 songs").assertExists()
        // Nothing is unresolved, so there is no chip.
        compose.onAllNodesWithText("not found", substring = true).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }

        compose.onAllNodesWithText("Two")[1].performClick()
        compose.onNodeWithText(string(R.string.play)).performClick()

        val paths = listOf("Two", "One", "Two").map { "/storage/emulated/0/Music/$it.flac" }
        assertEquals(listOf(Triple(paths, 2, false), Triple(paths, 0, false)), recorder.played)
    }

    @Test
    fun readsTheFileAgainOnEveryOpen() {
        val id = link("One.flac\n")
        val viewModel = show(id)
        waitForText("1 song")

        access.files[listUri] = "One.flac\nTwo.flac\n".toByteArray()
        viewModel.load()

        waitForText("2 songs")
    }

    @Test
    fun unresolvedChipOpensList() {
        link("One.flac\nmissing/gone.flac\n")
        show(runBlocking { sources.sources.first() }.single().id)

        waitForText("1 entry not found")
        compose.onNodeWithText("missing/gone.flac").assertDoesNotExist()
        compose.onNodeWithText("1 entry not found").performClick()

        compose.onNodeWithText("missing/gone.flac").assertExists()
        compose.onNodeWithText("Line 2").assertExists()
        compose.onNodeWithText(string(R.string.close)).performClick()
        compose.onNodeWithText("missing/gone.flac").assertDoesNotExist()
    }

    @Test
    fun importCreatesPlaylist() {
        val recorder = Recorder()
        show(link("Two.flac\nOne.flac\n"), recorder = recorder)
        waitForText("2 songs")

        compose.onNodeWithText(string(R.string.import_as_playlist)).performClick()

        waitFor("the playlist being created") { runBlocking { repository.playlists.first() }.size == 1 }
        val created = runBlocking { repository.playlists.first() }.single()
        assertEquals("mix", created.name)
        assertEquals(listOf("Two", "One"), runBlocking { repository.tracks(created.id).first() }.map { it.title })
        // Nothing was left out, so no list is shown.
        assertTrue(recorder.opened.isEmpty())
        compose.onNodeWithText(string(R.string.open_playlist)).assertDoesNotExist()
    }

    @Test
    fun importShowsTheUnresolvedListOnce() {
        val recorder = Recorder()
        show(link("One.flac\nmissing/gone.flac\n"), recorder = recorder)
        waitForText("1 entry not found")

        compose.onNodeWithText(string(R.string.import_as_playlist)).performClick()

        waitForText(string(R.string.open_playlist))
        compose.onNodeWithText("missing/gone.flac").assertExists()
        val created = runBlocking { repository.playlists.first() }.single()
        assertEquals(1, created.trackCount)

        compose.onNodeWithText(string(R.string.open_playlist)).performClick()

        assertEquals(listOf(created.id), recorder.opened)
        compose.onNodeWithText(string(R.string.open_playlist)).assertDoesNotExist()
    }

    @Test
    fun unavailableSourceShowsRemove() {
        val recorder = Recorder()
        val id = link("One.flac\n")
        access.permissions.clear()
        show(id, recorder = recorder)

        waitForText(string(R.string.unavailable))
        compose.onNodeWithText(string(R.string.remove_link)).performClick()

        waitFor("going back") { recorder.backs == 1 }
        assertTrue(runBlocking { sources.sources.first() }.isEmpty())
        assertEquals(listOf(listUri), access.released)
    }

    @Test
    fun unavailableFileInFolderOffersNoRemove() {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3ALists"
        val child = "$tree/document/primary%3ALists%2Fgone.m3u8"
        access.names[tree] = "Lists"
        access.trees[tree] = listOf(DocumentChild(child, "gone.m3u8"))
        access.permissions += tree
        val id = runBlocking { sources.add(tree, isTree = true) }!!
        show(id, childUri = child)

        waitForText(string(R.string.unavailable))
        compose.onNodeWithText(string(R.string.remove_link)).assertDoesNotExist()
    }

    @Test
    fun playlistsScreenListsLinkedSources() {
        val linked = listOf(
            LinkedSource(1, "content://a", isTree = false, displayName = "mix.m3u8", available = true),
            LinkedSource(2, "content://b", isTree = true, displayName = "Lists", available = false),
        )
        val opened = mutableListOf<Long>()
        val removed = mutableListOf<Long>()
        var file = 0
        var folder = 0
        compose.setContent {
            MireliaTheme {
                PlaylistsScreen(
                    PlaylistsState(emptyList(), linked),
                    PlaylistsActions({}, {}, {}, { file++ }, { folder++ }, { opened += it }, { removed += it }),
                )
            }
        }

        compose.onNodeWithText(string(R.string.link_playlist_file)).performClick()
        compose.onNodeWithText(string(R.string.link_playlist_folder)).performClick()
        // Only the unavailable source says so.
        compose.onAllNodesWithText(string(R.string.unavailable)).fetchSemanticsNodes().let { assertEquals(1, it.size) }
        compose.onNodeWithText("mix.m3u8").performClick()

        assertEquals(1, file)
        assertEquals(1, folder)
        assertEquals(listOf(1L), opened)
        assertTrue(removed.isEmpty())
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
