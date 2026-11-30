package app.rly3h.mirelia.ui.albums

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.getBoundsInRoot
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
import app.rly3h.mirelia.library.AlbumItem
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.library.db.albumKey
import app.rly3h.mirelia.playback.PlayerUiState
import app.rly3h.mirelia.ui.nav.AlbumDetail
import app.rly3h.mirelia.ui.nav.Albums
import app.rly3h.mirelia.ui.nav.screenTag
import app.rly3h.mirelia.ui.shell.AppShell
import app.rly3h.mirelia.ui.testTrack
import app.rly3h.mirelia.ui.theme.MireliaTheme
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

// A tall screen, so the detail header does not push the first tracks out of the lazy list.
@Config(qualifiers = "w411dp-h1000dp")
@RunWith(RobolectricTestRunner::class)
class AlbumsScreenTest {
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

    private fun string(id: Int) = compose.activity.getString(id)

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
    fun gridShowsAlbums() {
        val albums = listOf(AlbumItem("a", "First Album", "First Artist", 3, artworkPath = null))
        compose.setContent {
            MireliaTheme { AlbumsScreen(AlbumsState(albums), AlbumsActions({}, {})) }
        }

        compose.onNodeWithText("First Album").assertExists()
        compose.onNodeWithText("First Artist").assertExists()
    }

    @Test
    fun gridLabelsMissingNames() {
        val albums = listOf(AlbumItem("b", null, null, 1, artworkPath = null))
        compose.setContent {
            MireliaTheme { AlbumsScreen(AlbumsState(albums), AlbumsActions({}, {})) }
        }

        compose.onNodeWithText(string(R.string.unknown_album)).assertExists()
        compose.onNodeWithText(string(R.string.unknown_artist)).assertExists()
    }

    @Test
    fun tapOpensDetail() {
        // The shell reads the app's own database, so the album goes in there.
        val graph = (ApplicationProvider.getApplicationContext<Context>() as MireliaApplication).graph
        runBlocking {
            graph.trackDao.upsertAll(listOf(testTrack("/music/a/1.flac", "Opening", "Band", "Album A", trackNumber = 1)))
        }
        val backStack = NavBackStack<NavKey>(Albums)
        compose.setContent {
            MireliaTheme { AppShell(PlayerUiState(), true, {}, {}, {}, backStack = backStack) }
        }
        waitForText("Album A")

        compose.onNodeWithText("Album A").performClick()

        val key = AlbumDetail(albumKey(null, "Album A", "/music/a/1.flac"))
        assertEquals(listOf<NavKey>(Albums, key), backStack.toList())
        compose.onNodeWithTag(screenTag(key)).assertExists()
        waitForText("Opening")
    }

    private fun insertUnorderedAlbum(): String {
        val tracks = listOf(
            testTrack("/music/a/d2t1.flac", "Mike", "Band", "Album A", "Band", discNumber = 2, trackNumber = 1, year = 2001),
            testTrack("/music/a/d1t2.flac", "Alpha", "Band", "Album A", "Band", discNumber = 1, trackNumber = 2, year = 1999),
            testTrack("/music/a/d1t1.flac", "Zulu", "Band", "Album A", "Band", discNumber = 1, trackNumber = 1),
        )
        runBlocking { db.trackDao().upsertAll(tracks) }
        return tracks[0].albumKey
    }

    private fun showDetail(albumKey: String, played: MutableList<List<String>>) {
        val viewModel = AlbumDetailViewModel(albumKey, LibraryRepository(db.trackDao()))
        val key = AlbumDetail(albumKey)
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme {
                AlbumDetailScreen(key, state, AlbumDetailActions({ paths, index, _ -> played += paths.drop(index) }, {}))
            }
        }
        waitForText("Zulu")
    }

    @Test
    fun detailOrdersByDiscThenTrack() {
        showDetail(insertUnorderedAlbum(), mutableListOf())

        val tops = listOf("Zulu", "Alpha", "Mike").map { compose.onNodeWithText(it).getBoundsInRoot().top }
        assertTrue("tracks are not in disc and track order: $tops", tops[0] < tops[1] && tops[1] < tops[2])
        compose.onNodeWithText("Band · 1999").assertExists()
    }

    @Test
    fun detailPlayStartsAtFirstTrack() {
        val played = mutableListOf<List<String>>()
        showDetail(insertUnorderedAlbum(), played)

        compose.onNodeWithText(string(R.string.play)).performClick()

        assertEquals(listOf("/music/a/d1t1.flac", "/music/a/d1t2.flac", "/music/a/d2t1.flac"), played.single())
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
