package app.rly3h.mirelia.ui.player

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.media3.common.C
import androidx.media3.common.Player
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playback.PlayerUiState
import app.rly3h.mirelia.playback.nextRepeatMode
import app.rly3h.mirelia.ui.theme.MireliaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlayerScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int) = compose.activity.getString(id)

    // No mediaId, so Coil is not asked for artwork (that would load the native library).
    private val track = PlayerUiState(
        hasMedia = true,
        title = "Title",
        artist = "Artist",
        canNext = true,
        canSeek = true,
        durationMs = 200_000,
        positionMs = 5_000,
    )

    private fun setScreen(
        initial: PlayerUiState = track,
        actions: PlayerActions = PlayerActions(),
        nowElapsedMs: () -> Long = { 0L },
    ) {
        compose.setContent {
            MireliaTheme { PlayerScreen(initial, actions, onCollapse = {}, nowElapsedMs = nowElapsedMs) }
        }
    }

    @Test
    fun transportButtonsInvokeActions() {
        val calls = mutableListOf<String>()
        val shuffles = mutableListOf<Boolean>()
        setScreen(
            actions = PlayerActions(
                onTogglePlay = { calls += "toggle" },
                onPrevious = { calls += "previous" },
                onNext = { calls += "next" },
                onSetShuffle = { shuffles += it },
            ),
        )

        compose.onNodeWithContentDescription(text(R.string.previous)).performClick()
        compose.onNodeWithContentDescription(text(R.string.play)).performClick()
        compose.onNodeWithContentDescription(text(R.string.next)).performClick()
        compose.onNodeWithContentDescription(text(R.string.shuffle)).performClick()

        assertEquals(listOf("previous", "toggle", "next"), calls)
        assertEquals(listOf(true), shuffles)
    }

    @Test
    fun nextIsDisabledWhenThereIsNoNext() {
        setScreen(track.copy(canNext = false))
        compose.onNodeWithContentDescription(text(R.string.next)).assertIsNotEnabled()
    }

    @Test
    fun showsPauseWhilePlaying() {
        setScreen(track.copy(showPause = true))
        compose.onNodeWithContentDescription(text(R.string.pause)).assertExists()
    }

    @Test
    fun repeatCyclesOffAllOne() {
        var state by mutableStateOf(track)
        compose.setContent {
            MireliaTheme {
                PlayerScreen(
                    state,
                    PlayerActions(onCycleRepeat = { state = state.copy(repeatMode = nextRepeatMode(state.repeatMode)) }),
                    onCollapse = {},
                    nowElapsedMs = { 0L },
                )
            }
        }

        val seen = mutableListOf<Int>()
        repeat(4) {
            seen += state.repeatMode
            val description = when (state.repeatMode) {
                Player.REPEAT_MODE_ALL -> R.string.repeat_all
                Player.REPEAT_MODE_ONE -> R.string.repeat_one
                else -> R.string.repeat_off
            }
            compose.onNodeWithContentDescription(text(description)).performClick()
        }

        assertEquals(
            listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF),
            seen,
        )
        assertEquals(Player.REPEAT_MODE_ALL, state.repeatMode)
    }

    @Test
    fun noTickWhilePaused() {
        compose.mainClock.autoAdvance = false
        var reads = 0
        val clock = { reads++; compose.mainClock.currentTime }
        setScreen(track.copy(isPlaying = false), nowElapsedMs = clock)
        compose.mainClock.advanceTimeByFrame()
        val readsAtStart = reads
        compose.onNodeWithTag(POSITION_LABEL_TAG).assertTextEquals("0:05")

        compose.mainClock.advanceTimeBy(10_000)

        compose.onNodeWithTag(POSITION_LABEL_TAG).assertTextEquals("0:05")
        assertEquals(readsAtStart, reads)
    }

    @Test
    fun tickAdvancesWhilePlaying() {
        compose.mainClock.autoAdvance = false
        var reads = 0
        val clock = { reads++; compose.mainClock.currentTime }
        setScreen(track.copy(isPlaying = true, positionAtElapsedMs = compose.mainClock.currentTime), nowElapsedMs = clock)
        compose.mainClock.advanceTimeByFrame()
        val readsAtStart = reads
        compose.onNodeWithTag(POSITION_LABEL_TAG).assertTextEquals("0:05")

        compose.mainClock.advanceTimeBy(3_000)

        compose.onNodeWithTag(POSITION_LABEL_TAG).assertTextEquals("0:08")
        assertTrue(reads > readsAtStart)
    }

    @Test
    fun tickStopsAtTheDuration() {
        compose.mainClock.autoAdvance = false
        var reads = 0
        val clock = { reads++; compose.mainClock.currentTime }
        setScreen(
            track.copy(isPlaying = true, positionMs = 58_500, durationMs = 60_000, positionAtElapsedMs = compose.mainClock.currentTime),
            nowElapsedMs = clock,
        )
        compose.mainClock.advanceTimeBy(5_000)
        val readsAtEnd = reads
        compose.onNodeWithTag(POSITION_LABEL_TAG).assertTextEquals("1:00")

        compose.mainClock.advanceTimeBy(60_000)

        assertEquals(readsAtEnd, reads)
    }

    @Test
    fun unknownDurationDisablesTheSliderAtZero() {
        setScreen(track.copy(durationMs = C.TIME_UNSET, positionMs = 5_000))

        compose.onNodeWithTag(POSITION_LABEL_TAG).assertTextEquals("0:05")
        compose.onNodeWithTag(SEEK_SLIDER_TAG).assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0f, 0f..1f)))
    }

    @Test
    fun sliderFollowsThePosition() {
        setScreen(track.copy(positionMs = 50_000))

        compose.onNodeWithTag(SEEK_SLIDER_TAG)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.25f, 0f..1f)))
    }

    @Test
    fun releasingTheSliderSeeksToThatPosition() {
        val seeks = mutableListOf<Long>()
        setScreen(actions = PlayerActions(onSeekTo = { seeks += it }))

        compose.onNodeWithTag(SEEK_SLIDER_TAG).performTouchInput { click(percentOffset(0.5f, 0.5f)) }

        assertEquals(1, seeks.size)
        // Half of 200 s, within the slider's pixel rounding.
        assertTrue("seeked to ${seeks.single()}", seeks.single() in 95_000L..105_000L)
    }

    @Test
    fun noSeekWhileTheStreamCannotSeek() {
        val seeks = mutableListOf<Long>()
        setScreen(track.copy(canSeek = false), PlayerActions(onSeekTo = { seeks += it }))

        compose.onNodeWithTag(SEEK_SLIDER_TAG).assertIsNotEnabled()
        assertTrue(seeks.isEmpty())
    }
}
