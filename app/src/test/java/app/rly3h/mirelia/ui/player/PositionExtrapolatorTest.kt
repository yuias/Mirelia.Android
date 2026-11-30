package app.rly3h.mirelia.ui.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PositionExtrapolatorTest {
    private fun playing(positionMs: Long = 10_000, atElapsedMs: Long = 1_000, durationMs: Long = 60_000) =
        PositionExtrapolator(positionMs, atElapsedMs, durationMs, isPlaying = true)

    @Test
    fun extrapolatesWhilePlaying() {
        assertEquals(10_000L, playing().at(1_000))
        assertEquals(12_500L, playing().at(3_500))
    }

    @Test
    fun frozenWhenPaused() {
        val paused = playing().copy(isPlaying = false)
        assertEquals(10_000, paused.at(1_000))
        assertEquals(10_000, paused.at(500_000))
        assertNull(paused.delayToNextSecondMs(500_000))
    }

    @Test
    fun clampedToDuration() {
        assertEquals(60_000L, playing().at(1_000 + 100_000))
        // A clock reading from before the state was read does not move the position back.
        assertEquals(10_000L, playing().at(0))
    }

    @Test
    fun unknownDurationIsNotClamped() {
        assertEquals(110_000L, playing(durationMs = C.TIME_UNSET).at(101_000))
    }

    @Test
    fun ticksAtWholeSeconds() {
        assertEquals(1_000L, playing(positionMs = 10_000).delayToNextSecondMs(1_000))
        assertEquals(250L, playing(positionMs = 10_000).delayToNextSecondMs(1_750))
        assertEquals(1_000L, playing(durationMs = C.TIME_UNSET).delayToNextSecondMs(1_000))
    }

    @Test
    fun lastTickLandsOnDurationAndThenStops() {
        val extrapolator = playing(positionMs = 59_400)
        assertEquals(600L, extrapolator.delayToNextSecondMs(1_000))
        assertEquals(60_000L, extrapolator.at(1_600))
        assertNull(extrapolator.delayToNextSecondMs(1_600))
        assertNull(extrapolator.delayToNextSecondMs(9_000_000))
    }
}
