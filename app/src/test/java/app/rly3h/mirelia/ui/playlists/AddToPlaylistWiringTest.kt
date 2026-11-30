package app.rly3h.mirelia.ui.playlists

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.AlbumItem
import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.ui.albums.AlbumDetailActions
import app.rly3h.mirelia.ui.albums.AlbumDetailScreen
import app.rly3h.mirelia.ui.albums.AlbumDetailState
import app.rly3h.mirelia.ui.nav.AlbumDetail
import app.rly3h.mirelia.ui.songs.SongsActions
import app.rly3h.mirelia.ui.songs.SongsScreen
import app.rly3h.mirelia.ui.songs.SongsState
import app.rly3h.mirelia.ui.theme.MireliaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A tall screen, so every row of the lists below is composed.
@Config(qualifiers = "w411dp-h1000dp")
@RunWith(RobolectricTestRunner::class)
class AddToPlaylistWiringTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    // No artwork path, so Coil is not asked for artwork (that would load the native library).
    private fun song(n: Int) = SongItem(
        path = "/music/$n.flac",
        title = "Title $n",
        artist = "Artist",
        album = "Album",
        durationMs = 1000,
        trackNumber = n,
        discNumber = null,
        artworkPath = null,
        id = 100L + n,
    )

    private val opened = mutableListOf<List<Long>>()
    private var dismissals = 0

    // A stand-in for the real sheet, which is covered by its own tests.
    private val fakeSheet: AddToPlaylistSlot = { trackIds, onDismiss ->
        opened += trackIds
        Text("sheet ${trackIds.joinToString()}")
        TextButton(onClick = { dismissals++; onDismiss() }) { Text("close") }
    }

    private fun string(id: Int) = compose.activity.getString(id)

    private fun openMenu(index: Int) {
        compose.onAllNodesWithContentDescription(string(R.string.more_options))[index].performClick()
    }

    @Test
    fun songRowMenuOpensSheetWithTrack() {
        val songs = (1..3).map(::song)
        compose.setContent {
            MireliaTheme {
                SongsScreen(SongsState(songs), SongsActions({ _, _, _ -> }, {}, {}, addToPlaylist = fakeSheet))
            }
        }
        compose.onNodeWithText("sheet 102").assertDoesNotExist()

        openMenu(1)
        compose.onNodeWithText(string(R.string.add_to_playlist)).performClick()

        compose.onNodeWithText("sheet 102").assertExists()
        assertEquals(listOf(listOf(102L)), opened)

        compose.onNodeWithText("close").performClick()
        compose.onNodeWithText("sheet 102").assertDoesNotExist()
        assertEquals(1, dismissals)
    }

    @Test
    fun albumHeaderActionOpensSheetWithAllTracks() {
        val state = AlbumDetailState(
            album = AlbumItem("a", "Album", "Artist", 3, artworkPath = null),
            tracks = (1..3).map(::song),
        )
        compose.setContent {
            MireliaTheme {
                AlbumDetailScreen(AlbumDetail("a"), state, AlbumDetailActions({ _, _, _ -> }, {}, addToPlaylist = fakeSheet))
            }
        }

        // The menus of the rows come first in the semantics tree, the one in the top bar last.
        openMenu(3)
        compose.onNodeWithText(string(R.string.add_album_to_playlist)).performClick()

        compose.onNodeWithText("sheet 101, 102, 103").assertExists()
        assertEquals(listOf(listOf(101L, 102L, 103L)), opened)
    }

    @Test
    fun albumRowMenuOpensSheetWithTrack() {
        val state = AlbumDetailState(
            album = AlbumItem("a", "Album", "Artist", 3, artworkPath = null),
            tracks = (1..3).map(::song),
        )
        compose.setContent {
            MireliaTheme {
                AlbumDetailScreen(AlbumDetail("a"), state, AlbumDetailActions({ _, _, _ -> }, {}, addToPlaylist = fakeSheet))
            }
        }

        openMenu(2)
        compose.onNodeWithText(string(R.string.add_to_playlist)).performClick()

        compose.onNodeWithText("sheet 103").assertExists()
        assertEquals(listOf(listOf(103L)), opened)
    }
}
