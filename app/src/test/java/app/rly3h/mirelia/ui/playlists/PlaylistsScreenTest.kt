package app.rly3h.mirelia.ui.playlists

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.MireliaApplication
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.playlist.LinkedSource
import app.rly3h.mirelia.playlist.PlaylistItem
import app.rly3h.mirelia.playlist.PlaylistRepository
import app.rly3h.mirelia.ui.nav.PlaylistDetail
import app.rly3h.mirelia.ui.testTrack
import app.rly3h.mirelia.ui.theme.MireliaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class PlaylistsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: MireliaDatabase
    private lateinit var repository: PlaylistRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), MireliaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PlaylistRepository(db.playlistDao())
    }

    @After
    fun tearDown() = db.close()

    private fun string(id: Int) = compose.activity.getString(id)

    // Room delivers on its own threads, which the Compose test clock does not wait for, so this
    // sleeps in real time between checks.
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

    private fun waitForNoText(text: String) =
        waitFor("\"$text\" disappearing") { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    private fun insertTracks(vararg names: String): List<Long> = runBlocking {
        db.trackDao().upsertAll(names.map { testTrack("/music/$it.flac", it, "Artist") })
        val byTitle = db.trackDao().byPaths(names.map { "/music/$it.flac" }).associate { it.title to it.id }
        names.map { byTitle.getValue(it) }
    }

    private fun click(text: String) = compose.onNodeWithText(text).performClick()

    // The menus of the rows come first in the semantics tree, the one in the top bar last.
    private fun openMenu(index: Int) {
        val menus = compose.onAllNodesWithContentDescription(string(R.string.more_options))
        menus[if (index >= 0) index else menus.fetchSemanticsNodes().size + index].performClick()
    }

    @Test
    fun createPlaylistDialogCreates() {
        val viewModel = PlaylistsViewModel(repository)
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme { PlaylistsScreen(state, PlaylistsActions({}, { viewModel.create(it) }, {})) }
        }

        click(string(R.string.new_playlist))
        // The confirm button is disabled while the name is blank.
        compose.onNodeWithText(string(R.string.create)).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("  Road trip ")
        click(string(R.string.create))

        waitForText("Road trip")
        assertEquals(listOf("Road trip"), runBlocking { repository.playlists.first() }.map { it.name })
        compose.onNodeWithText("0 songs").assertExists()
    }

    @Config(qualifiers = "w411dp-h1000dp")
    @Test
    fun listsPlaylistsAboveTheCreateAndLinkRows() {
        val linked = listOf(LinkedSource(1, "content://a", isTree = false, displayName = "mix.m3u8", available = true))
        compose.setContent {
            MireliaTheme {
                PlaylistsScreen(PlaylistsState(listOf(PlaylistItem(7, "Gym", 2)), linked), PlaylistsActions({}, {}, {}))
            }
        }

        val tops = listOf(
            "Gym",
            "mix.m3u8",
            string(R.string.new_playlist),
            string(R.string.link_playlist_file),
            string(R.string.link_playlist_folder),
        ).map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
    }

    // A tall screen, so every row is composed. Not for the tests with a name dialog: under Robolectric
    // at this size any AlertDialog with a text field (a bare OutlinedTextField too) never becomes idle.
    @Config(qualifiers = "w411dp-h1000dp")
    @Test
    fun detailShowsTracksAndPlays() {
        val played = mutableListOf<Triple<List<String>, Int, Boolean>>()
        val ids = insertTracks("One", "Two")
        val id = runBlocking { repository.create("Mix", listOf(ids[1], ids[0], ids[1])) }
        val viewModel = PlaylistDetailViewModel(id, repository)
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme {
                PlaylistDetailScreen(
                    PlaylistDetail(id),
                    state,
                    PlaylistDetailActions({ paths, index, shuffle -> played += Triple(paths, index, shuffle) }, {}, {}, {}, {}, { _, _ -> }),
                )
            }
        }
        waitForText("Mix")

        // The track in the list twice is shown twice, in the order of the playlist.
        waitFor("three rows") { compose.onAllNodesWithText("Two").fetchSemanticsNodes().size == 2 }
        compose.onAllNodesWithText("Two")[1].performClick()
        compose.onNodeWithText(string(R.string.play)).performClick()

        val paths = listOf("/music/Two.flac", "/music/One.flac", "/music/Two.flac")
        assertEquals(listOf(Triple(paths, 2, false), Triple(paths, 0, false)), played)
        compose.onNodeWithText("3 songs").assertExists()
    }

    @Config(qualifiers = "w411dp-h1000dp")
    @Test
    fun rowMenuMovesAndRemoves() {
        val moves = mutableListOf<Pair<Int, Int>>()
        val removals = mutableListOf<Int>()
        val songs = (0..2).map { SongItem("/music/$it.flac", "Song $it", null, null, 1000, null, null, null, id = it.toLong()) }
        compose.setContent {
            MireliaTheme {
                PlaylistDetailScreen(
                    PlaylistDetail(1),
                    PlaylistDetailState(PlaylistItem(1, "Mix", 3), songs),
                    PlaylistDetailActions({ _, _, _ -> }, {}, {}, {}, { removals += it }, { from, to -> moves += from to to }),
                )
            }
        }

        // The first row has no "Move up", the last no "Move down".
        openMenu(0)
        compose.onNodeWithText(string(R.string.move_up)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.move_down)).performClick()
        openMenu(1)
        compose.onNodeWithText(string(R.string.move_up)).performClick()
        openMenu(2)
        compose.onNodeWithText(string(R.string.move_down)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.remove_from_playlist)).performClick()

        assertEquals(listOf(0 to 1, 1 to 0), moves)
        assertEquals(listOf(2), removals)
    }

    @Test
    fun addToPlaylistSheetAddsTrack() {
        // The real sheet reads the app's own database, so the playlists and tracks go in there.
        val graph = (ApplicationProvider.getApplicationContext<Context>() as MireliaApplication).graph
        val ids = runBlocking {
            graph.trackDao.upsertAll(listOf("One", "Two").map { testTrack("/music/$it.flac", it, "Artist") })
            graph.trackDao.byPaths(listOf("/music/One.flac", "/music/Two.flac")).sortedBy { it.title }.map { it.id }
        }
        val gym = runBlocking { graph.playlistRepository.create("Gym", listOf(ids[1])) }
        var dismissed = 0
        compose.setContent { MireliaTheme { AddToPlaylistSheet(ids.take(1)) { dismissed++ } } }
        waitForText("Gym")

        click("Gym")

        waitFor("the track being added") { runBlocking { graph.playlistRepository.tracks(gym).first() }.size == 2 }
        assertEquals(listOf("Two", "One"), runBlocking { graph.playlistRepository.tracks(gym).first() }.map { it.title })
        assertEquals(1, dismissed)
    }

    @Test
    fun addToPlaylistSheetCreatesPlaylistWithTracks() {
        val graph = (ApplicationProvider.getApplicationContext<Context>() as MireliaApplication).graph
        val ids = runBlocking {
            graph.trackDao.upsertAll(listOf("One", "Two").map { testTrack("/music/$it.flac", it, "Artist") })
            graph.trackDao.byPaths(listOf("/music/One.flac", "/music/Two.flac")).sortedBy { it.title }.map { it.id }
        }
        var dismissed = 0
        compose.setContent { MireliaTheme { AddToPlaylistSheet(ids) { dismissed++ } } }

        click(string(R.string.new_playlist))
        compose.onNode(hasSetTextAction()).performTextInput("Fresh")
        click(string(R.string.create))

        waitFor("the playlist being created") { runBlocking { graph.playlistRepository.playlists.first() }.size == 1 }
        val created = runBlocking { graph.playlistRepository.playlists.first() }.single()
        assertEquals("Fresh", created.name)
        waitFor("the tracks being added") { runBlocking { graph.playlistRepository.tracks(created.id).first() }.size == 2 }
        assertEquals(1, dismissed)
    }

    @Test
    fun sheetListsPlaylistsWithCounts() {
        val playlists = listOf(PlaylistItem(7, "Gym", 2), PlaylistItem(9, "Study", 0))
        val picked = mutableListOf<Long>()
        compose.setContent { MireliaTheme { AddToPlaylistSheetContent(playlists, { picked += it }, {}, {}) } }

        compose.onNodeWithText("2 songs").assertExists()
        click("Study")

        assertEquals(listOf(9L), picked)
    }

    @Test
    fun renameDialogPutsTheCursorAfterTheName() {
        val id = runBlocking { repository.create("Old name") }
        val viewModel = PlaylistDetailViewModel(id, repository)
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme {
                PlaylistDetailScreen(
                    PlaylistDetail(id),
                    state,
                    PlaylistDetailActions({ _, _, _ -> }, {}, viewModel::rename, {}, {}, { _, _ -> }),
                )
            }
        }
        waitForText("Old name")

        openMenu(-1)
        click(string(R.string.rename_action))

        compose.onNode(hasSetTextAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange("Old name".length)))
    }

    @Test
    fun renameAndDeleteFromMenu() {
        val ids = insertTracks("One")
        val id = runBlocking { repository.create("Old name", listOf(ids[0])) }
        val viewModel = PlaylistDetailViewModel(id, repository)
        var backs = 0
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme {
                PlaylistDetailScreen(
                    PlaylistDetail(id),
                    state,
                    PlaylistDetailActions(
                        { _, _, _ -> }, { backs++ }, viewModel::rename, { viewModel.delete { backs++ } }, {}, { _, _ -> },
                    ),
                )
            }
        }
        waitForText("Old name")

        openMenu(-1)
        click(string(R.string.rename_action))
        compose.onNode(hasSetTextAction()).performTextReplacement("New name")
        click(string(R.string.rename))
        waitForText("New name")
        waitForNoText("Old name")

        openMenu(-1)
        compose.onNodeWithText(string(R.string.delete_action)).performClick()
        compose.onNodeWithText(string(R.string.delete)).performClick()

        waitFor("the playlist being deleted") { runBlocking { repository.playlists.first() }.isEmpty() }
        waitFor("going back") { backs == 1 }
        // The track stays in the library.
        assertEquals(1, runBlocking { db.trackDao().songs().first() }.size)
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
