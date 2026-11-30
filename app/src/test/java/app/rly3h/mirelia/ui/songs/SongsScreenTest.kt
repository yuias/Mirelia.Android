package app.rly3h.mirelia.ui.songs

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.ui.theme.MireliaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SongsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private class Played(val paths: List<String>, val index: Int, val shuffle: Boolean)

    private val played = mutableListOf<Played>()

    // No artwork path, so Coil is not asked for artwork (that would load the native library).
    private fun song(n: Int) = SongItem(
        path = "/music/$n.flac",
        title = "Title $n",
        artist = "Artist $n".takeIf { n != 3 },
        album = "Album $n",
        durationMs = 1000,
        trackNumber = n,
        discNumber = null,
        artworkPath = null,
    )

    private fun setScreen(state: SongsState) {
        compose.setContent {
            MireliaTheme {
                SongsScreen(
                    state,
                    SongsActions(
                        onPlay = { paths, index, shuffle -> played += Played(paths, index, shuffle) },
                        onRefresh = {},
                        onOpenSettings = {},
                    ),
                )
            }
        }
    }

    private fun string(id: Int) = compose.activity.getString(id)

    @Test
    fun showsTitlesFromState() {
        setScreen(SongsState(listOf(song(1), song(2), song(3))))

        compose.onNodeWithText("Title 1").assertExists()
        compose.onNodeWithText("Artist 1 · Album 1").assertExists()
        compose.onNodeWithText("Title 3").assertExists()
        // A song without an artist shows the placeholder label before its album.
        compose.onNodeWithText("${string(R.string.unknown_artist)} · Album 3").assertExists()
    }

    @Test
    fun tapRowPlaysListFromIndex() {
        setScreen(SongsState(listOf(song(1), song(2), song(3))))

        compose.onNodeWithText("Title 2").performClick()

        assertEquals(1, played.size)
        assertEquals(listOf("/music/1.flac", "/music/2.flac", "/music/3.flac"), played[0].paths)
        assertEquals(1, played[0].index)
        assertEquals(false, played[0].shuffle)
    }

    @Test
    fun shuffleButtonPlaysShuffled() {
        setScreen(SongsState(listOf(song(1), song(2), song(3))))

        compose.onNodeWithText(string(R.string.shuffle)).performClick()

        assertEquals(1, played.size)
        assertEquals(3, played[0].paths.size)
        assertTrue(played[0].shuffle)
        assertTrue(played[0].index in 0..2)
    }

    @Test
    fun playButtonStartsAtFirstSong() {
        setScreen(SongsState(listOf(song(1), song(2))))

        compose.onNodeWithText(string(R.string.play)).performClick()

        assertEquals(0, played.single().index)
        assertEquals(false, played.single().shuffle)
    }

    @Test
    fun emptyStateShownWithoutSongs() {
        setScreen(SongsState(emptyList()))

        compose.onNodeWithText(string(R.string.no_songs)).assertExists()
        compose.onNodeWithText(string(R.string.shuffle)).assertDoesNotExist()
    }

    @Test
    fun nothingShownBeforeTheLibraryIsRead() {
        setScreen(SongsState(songs = null))

        compose.onNodeWithText(string(R.string.no_songs)).assertDoesNotExist()
    }
}
