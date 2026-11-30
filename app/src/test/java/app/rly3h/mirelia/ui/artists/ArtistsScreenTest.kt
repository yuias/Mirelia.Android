package app.rly3h.mirelia.ui.artists

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.MireliaApplication
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.library.db.artistKey
import app.rly3h.mirelia.playback.PlayerUiState
import app.rly3h.mirelia.ui.nav.ArtistDetail
import app.rly3h.mirelia.ui.nav.Artists
import app.rly3h.mirelia.ui.nav.screenTag
import app.rly3h.mirelia.ui.shell.AppShell
import app.rly3h.mirelia.ui.testTrack
import app.rly3h.mirelia.ui.theme.MireliaTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A tall screen, so the detail header does not push the songs out of the lazy list.
@Config(qualifiers = "w411dp-h1000dp")
@RunWith(RobolectricTestRunner::class)
class ArtistsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: MireliaDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), MireliaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    // Room delivers on its own threads, which the Compose test clock does not wait for, so this
    // sleeps in real time between checks.
    private fun waitForText(text: String) {
        val deadline = System.nanoTime() + WAIT_MS * 1_000_000
        while (compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()) {
            check(System.nanoTime() < deadline) { "\"$text\" did not appear" }
            Thread.sleep(20)
            compose.waitForIdle()
        }
    }

    @Test
    fun listShowsCounts() {
        runBlocking {
            db.trackDao().upsertAll(
                listOf(
                    testTrack("/music/a/1.flac", "One", "Band", "Album A"),
                    testTrack("/music/a/2.flac", "Two", "Band", "Album A"),
                    testTrack("/music/b/1.flac", "Three", "Band", "Album B"),
                    testTrack("/music/c/1.flac", "Solo", "Duo", "Album C"),
                ),
            )
        }
        val viewModel = ArtistsViewModel(LibraryRepository(db.trackDao()))
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme { ArtistsScreen(state, ArtistsActions({}, {})) }
        }
        waitForText("Band")

        compose.onNodeWithText("2 albums · 3 songs").assertExists()
        compose.onNodeWithText("1 album · 1 song").assertExists()
    }

    @Test
    fun tapOpensDetailWithAlbumsAndSongs() {
        // The shell reads the app's own database, so the tracks go in there.
        val graph = (ApplicationProvider.getApplicationContext<Context>() as MireliaApplication).graph
        runBlocking {
            graph.trackDao.upsertAll(
                listOf(
                    testTrack("/music/a/1.flac", "Opening", "Band", "Album A", trackNumber = 1),
                    testTrack("/music/b/1.flac", "Closing", "Band", "Album B", trackNumber = 1),
                    testTrack("/music/c/1.flac", "Other Artist Song", "Duo", "Album C", trackNumber = 1),
                ),
            )
        }
        val backStack = NavBackStack<NavKey>(Artists)
        compose.setContent {
            MireliaTheme { AppShell(PlayerUiState(), true, {}, {}, {}, backStack = backStack) }
        }
        waitForText("Band")

        compose.onNodeWithText("Band").performClick()

        val key = ArtistDetail(artistKey(null, "Band"))
        assertEquals(listOf<NavKey>(Artists, key), backStack.toList())
        compose.onNodeWithTag(screenTag(key)).assertExists()
        waitForText("Opening")
        compose.onNodeWithText("Closing").assertExists()
        compose.onNodeWithText("Album A").assertExists()
        compose.onNodeWithText("Album B").assertExists()
        compose.onNodeWithText("Other Artist Song").assertDoesNotExist()
        compose.onNodeWithText("Album C").assertDoesNotExist()
    }

    @Test
    fun unknownArtistGroupedUnderPlaceholderLabel() {
        runBlocking {
            db.trackDao().upsertAll(
                listOf(
                    testTrack("/music/a/1.flac", "No Tag", artist = null),
                    testTrack("/music/b/1.flac", "Blank Tag", artist = ""),
                    testTrack("/music/c/1.flac", "Known", artist = "Band"),
                ),
            )
        }
        val viewModel = ArtistsViewModel(LibraryRepository(db.trackDao()))
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme { ArtistsScreen(state, ArtistsActions({}, {})) }
        }
        val unknown = compose.activity.getString(R.string.unknown_artist)
        waitForText(unknown)

        // One group for both untagged tracks, labelled instead of shown with an empty name.
        compose.onAllNodesWithText(unknown).assertCountEquals(1)
        compose.onNodeWithText("2 songs", substring = true).assertExists()
    }

    @Test
    fun detailPlaysSongsFromTappedRow() {
        runBlocking {
            db.trackDao().upsertAll(
                listOf(
                    testTrack("/music/a/2.flac", "Second", "Band", "Album A", trackNumber = 2),
                    testTrack("/music/a/1.flac", "First", "Band", "Album A", trackNumber = 1),
                ),
            )
        }
        val key = ArtistDetail(artistKey(null, "Band"))
        val viewModel = ArtistDetailViewModel(key.artistKey, LibraryRepository(db.trackDao()))
        val played = mutableListOf<Triple<List<String>, Int, Boolean>>()
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme {
                ArtistDetailScreen(key, state, ArtistDetailActions({ p, i, s -> played += Triple(p, i, s) }, {}, {}))
            }
        }
        waitForText("Second")

        compose.onNodeWithText("Second").performClick()

        assertEquals(Triple(listOf("/music/a/1.flac", "/music/a/2.flac"), 1, false), played.single())
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
