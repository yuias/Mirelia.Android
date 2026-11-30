package app.rly3h.mirelia.ui.player

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playback.PlayerUiState
import app.rly3h.mirelia.playback.QueueItem
import app.rly3h.mirelia.ui.theme.MireliaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class QueueViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int) = compose.activity.getString(id)

    // No artwork path, so Coil is not asked for artwork (that would load the native library).
    private fun item(index: Int) = QueueItem(index, "/music/$index.flac#1", "Title $index", "Artist $index", artworkPath = null)

    private val jumps = mutableListOf<Int>()
    private val moves = mutableListOf<Pair<Int, Int>>()
    private val removals = mutableListOf<Int>()

    private fun setView(queue: List<QueueItem>, currentIndex: Int, shuffle: Boolean = false) {
        compose.setContent {
            MireliaTheme {
                QueueView(
                    queue,
                    currentIndex,
                    shuffle,
                    onJumpTo = { jumps += it },
                    onMove = { from, to -> moves += from to to },
                    onRemove = { removals += it },
                )
            }
        }
    }

    private fun row(index: Int) = compose.onNodeWithTag(queueRowTag(item(index).id))

    private fun customAction(node: SemanticsNodeInteraction, label: String) =
        node.fetchSemanticsNode().config[SemanticsActions.CustomActions].firstOrNull { it.label == label }

    private fun invoke(node: SemanticsNodeInteraction, label: String) {
        val action = checkNotNull(customAction(node, label)) { "no action $label" }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
    }

    @Test
    fun showsNowPlayingAndUpNext() {
        setView((0..3).map(::item), currentIndex = 1)

        compose.onNodeWithTag(QUEUE_CURRENT_TAG).assertTextContains("Title 1")
        row(2).assertTextContains("Title 2")
        row(3).assertTextContains("Artist 3")
        // What already played is not part of Up Next.
        row(0).assertDoesNotExist()
    }

    @Test
    fun usesShuffleOrderWhenShuffled() {
        // Playlist indices in play order; the current item is playlist index 2.
        setView(listOf(2, 0, 3, 1).map(::item), currentIndex = 2, shuffle = true)

        compose.onNodeWithTag(QUEUE_CURRENT_TAG).assertTextContains("Title 2")
        val tops = listOf(0, 3, 1).map { row(it).getUnclippedBoundsInRoot().top }
        assertTrue("rows are in play order: $tops", tops == tops.sortedBy { it.value } && tops.distinct().size == 3)
    }

    @Test
    fun shuffleOffersNoReordering() {
        setView(listOf(2, 0, 3, 1).map(::item), currentIndex = 2, shuffle = true)

        assertEquals(null, customAction(row(0), text(R.string.move_up)))
        assertEquals(null, customAction(row(0), text(R.string.move_down)))
        invoke(row(0), text(R.string.remove_from_queue))
        assertEquals(listOf(0), removals)
    }

    @Test
    fun tapJumps() {
        setView((0..3).map(::item), currentIndex = 0)

        row(2).performClick()

        assertEquals(listOf(2), jumps)
    }

    @Test
    fun removeInvokesRemoveQueueItem() {
        setView((0..3).map(::item), currentIndex = 0)

        row(2).performTouchInput { swipeLeft() }
        compose.waitForIdle()

        assertEquals(listOf(2), removals)
    }

    @Test
    fun moveInvokesMoveQueueItem() {
        setView((0..3).map(::item), currentIndex = 0)

        invoke(row(1), text(R.string.move_down))
        invoke(row(3), text(R.string.move_up))

        // Each move names the playlist index the item takes over.
        assertEquals(listOf(1 to 2, 3 to 2), moves)
    }

    @Test
    fun firstAndLastRowsCannotMovePastTheEnds() {
        setView((0..3).map(::item), currentIndex = 0)

        assertEquals(null, customAction(row(1), text(R.string.move_up)))
        assertEquals(null, customAction(row(3), text(R.string.move_down)))
    }

    @Test
    fun upNextToggleSwapsArtworkForQueue() {
        compose.setContent {
            MireliaTheme {
                PlayerScreen(
                    PlayerUiState(hasMedia = true, title = "Title 1", currentIndex = 1, queue = (0..2).map(::item)),
                    PlayerActions(),
                    onCollapse = {},
                    nowElapsedMs = { 0L },
                )
            }
        }
        compose.onNodeWithTag(QUEUE_VIEW_TAG).assertDoesNotExist()

        compose.onNodeWithContentDescription(text(R.string.up_next)).performClick()
        compose.onNodeWithTag(QUEUE_VIEW_TAG).assertExists()

        compose.onNodeWithContentDescription(text(R.string.up_next)).performClick()
        compose.onNodeWithTag(QUEUE_VIEW_TAG).assertDoesNotExist()
    }
}
