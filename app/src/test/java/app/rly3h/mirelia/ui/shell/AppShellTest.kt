package app.rly3h.mirelia.ui.shell

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playback.PlayerUiState
import app.rly3h.mirelia.ui.nav.AlbumDetail
import app.rly3h.mirelia.ui.nav.Albums
import app.rly3h.mirelia.ui.nav.Songs
import app.rly3h.mirelia.ui.nav.Tab
import app.rly3h.mirelia.ui.nav.screenTag
import app.rly3h.mirelia.ui.nav.tabTag
import app.rly3h.mirelia.ui.theme.MireliaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppShellTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    // No mediaId, so the mini player does not ask Coil for artwork (that would load the native library).
    private val queued = PlayerUiState(hasMedia = true, title = "Title", artist = "Artist", showPause = true, canNext = true)

    private fun setShell(
        player: PlayerUiState,
        backStack: NavBackStack<NavKey> = NavBackStack(Songs),
        audioGranted: Boolean = true,
    ) {
        compose.setContent {
            MireliaTheme {
                AppShell(
                    player = player,
                    audioGranted = audioGranted,
                    onRequestAudio = {},
                    onTogglePlay = {},
                    onNext = {},
                    backStack = backStack,
                )
            }
        }
    }

    @Test
    fun tabsSwitchRootDestination() {
        val backStack = NavBackStack<NavKey>(Songs)
        setShell(PlayerUiState(), backStack)
        compose.onNodeWithTag(tabTag(Tab.SONGS)).assertIsSelected()
        compose.onNodeWithTag(screenTag(Songs)).assertExists()

        compose.onNodeWithTag(tabTag(Tab.ALBUMS)).performClick()

        compose.onNodeWithTag(tabTag(Tab.ALBUMS)).assertIsSelected()
        compose.onNodeWithTag(screenTag(Albums)).assertExists()
        compose.onNodeWithTag(screenTag(Songs)).assertDoesNotExist()
        assertEquals(listOf<NavKey>(Albums), backStack.toList())
    }

    @Test
    fun miniPlayerHiddenWhenNothingQueued() {
        setShell(PlayerUiState())
        compose.onNodeWithTag(MINI_PLAYER_TAG).assertDoesNotExist()
    }

    @Test
    fun miniPlayerTapExpandsPlayer() {
        setShell(queued)
        compose.onNodeWithTag(MINI_PLAYER_TAG).assertExists()
        compose.onNodeWithTag(FULL_PLAYER_TAG).assertDoesNotExist()

        compose.onNodeWithTag(MINI_PLAYER_TAG).performClick()

        compose.onNodeWithTag(FULL_PLAYER_TAG).assertExists()
    }

    @Test
    fun backCollapsesExpandedPlayer() {
        // Two entries, so the destination would take back if the player did not.
        val backStack = NavBackStack<NavKey>(Songs, AlbumDetail("album"))
        setShell(queued, backStack)
        compose.onNodeWithTag(MINI_PLAYER_TAG).performClick()
        compose.onNodeWithTag(FULL_PLAYER_TAG).assertExists()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

        compose.onNodeWithTag(FULL_PLAYER_TAG).assertDoesNotExist()
        compose.onNodeWithTag(MINI_PLAYER_TAG).assertExists()
        assertEquals(listOf<NavKey>(Songs, AlbumDetail("album")), backStack.toList())
    }

    @Test
    fun backCollapsesPlayerWhenAccessIsGrantedAfterStart() {
        val backStack = NavBackStack<NavKey>(Songs)
        val granted = mutableStateOf(false)
        compose.setContent {
            MireliaTheme {
                AppShell(queued, granted.value, {}, {}, {}, backStack = backStack)
            }
        }
        compose.runOnUiThread {
            granted.value = true
            backStack.add(AlbumDetail("album"))
        }
        compose.onNodeWithTag(MINI_PLAYER_TAG).performClick()
        compose.onNodeWithTag(FULL_PLAYER_TAG).assertExists()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

        compose.onNodeWithTag(FULL_PLAYER_TAG).assertDoesNotExist()
        assertEquals(listOf<NavKey>(Songs, AlbumDetail("album")), backStack.toList())
    }

    @Test
    fun accessPromptGivesWayToScreenOnceGranted() {
        val granted = mutableStateOf(false)
        var requests = 0
        compose.setContent {
            MireliaTheme {
                AppShell(PlayerUiState(), granted.value, { requests++ }, {}, {}, backStack = NavBackStack(Songs))
            }
        }
        compose.onNodeWithTag(screenTag(Songs)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.allow_music_access)).performClick()
        assertEquals(1, requests)

        granted.value = true

        compose.onNodeWithTag(screenTag(Songs)).assertExists()
    }
}
