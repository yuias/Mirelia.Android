package app.rly3h.mirelia.engine

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputSelectionTargetTest {
    private fun formatOf(bits: Int) = when (bits) {
        16 -> PcmFormat.I16
        24 -> PcmFormat.I24_PACKED
        else -> PcmFormat.I32
    }

    /** An entry in kHz and bits, stereo unless [channels] says otherwise. */
    private fun entry(khz: Double, bits: Int, bitPerfect: Boolean = true, channels: Int = 2) =
        MixerEntry((khz * 1000).roundToInt(), channels, if (channels == 1) 4 else 3, formatOf(bits), bitPerfect)

    private fun track(khz: Double, bitDepth: Int? = 16, channels: Int = 2) =
        TrackFormat((khz * 1000).roundToInt(), channels, bitDepth)

    @Test
    fun autoPrefersSameFamilyAtOrAboveSource() {
        val e48 = entry(48.0, 24)
        val e882 = entry(88.2, 24)
        val e96 = entry(96.0, 24)
        val entries = listOf(e48, e882, e96)

        assertEquals(e882, OutputSelection.target(entries, track(44.1)))
        assertEquals(e882, OutputSelection.target(entries, track(22.05)))
        assertEquals(e48, OutputSelection.target(entries, track(32.0)))
    }

    @Test
    fun autoFallsBackToSmallestAtOrAboveThenHighest() {
        val e48 = entry(48.0, 24)
        val e96 = entry(96.0, 24)
        val entries = listOf(e48, e96)

        assertEquals(e48, OutputSelection.target(entries, track(44.1)))
        assertEquals(e48, OutputSelection.target(entries, track(37.8)))
        assertEquals(e96, OutputSelection.target(entries, track(176.4)))
    }

    @Test
    fun autoPrefersBitPerfectTier() {
        val e48 = entry(48.0, 16)
        val entries = listOf(e48, entry(88.2, 24, bitPerfect = false), entry(96.0, 24, bitPerfect = false))

        assertEquals(e48, OutputSelection.target(entries, track(44.1, bitDepth = 24)))
    }

    @Test
    fun autoTakesDeepestAtTheRate() {
        val e32 = entry(96.0, 32)
        val entries = listOf(entry(96.0, 16), entry(96.0, 24), e32)

        assertEquals(e32, OutputSelection.target(entries, track(44.1)))
    }

    @Test
    fun explicitRateOverridesTierWhenListed() {
        val e882 = entry(88.2, 24)
        val e96 = entry(96.0, 24, bitPerfect = false)
        val entries = listOf(entry(48.0, 24), e882, e96)

        assertEquals(e96, OutputSelection.target(entries, track(44.1), usbRate = 96_000))
        // Unlisted: Auto.
        assertEquals(e882, OutputSelection.target(entries, track(44.1), usbRate = 192_000))
        // Listed only for another channel count: Auto.
        val monoOnly = listOf(entry(48.0, 24), e882, entry(96.0, 24, channels = 1))
        assertEquals(e882, OutputSelection.target(monoOnly, track(44.1), usbRate = 96_000))
    }

    @Test
    fun explicitBitsUsedOnlyAtTheChosenRate() {
        val e16 = entry(96.0, 16)
        val e24 = entry(96.0, 24)
        val both = listOf(e16, e24)
        assertEquals(e16, OutputSelection.target(both, track(44.1), usbBits = 16))
        assertEquals(e24, OutputSelection.target(both, track(44.1), usbBits = 32))

        // An explicit depth beats the tier preference at the rate.
        val defaultI16 = entry(96.0, 16, bitPerfect = false)
        assertEquals(defaultI16, OutputSelection.target(listOf(entry(96.0, 24), defaultI16), track(44.1), usbBits = 16))

        // The rate fell back to Auto; the depth is still matched at the Auto rate.
        val e48b16 = entry(48.0, 16)
        val entries = listOf(e48b16, entry(48.0, 24), entry(96.0, 24))
        assertEquals(e48b16, OutputSelection.target(entries, track(44.1), usbRate = 192_000, usbBits = 16))
    }

    @Test
    fun noEntryForChannelsGivesNoTarget() {
        assertNull(OutputSelection.target(listOf(entry(48.0, 24)), track(44.1, channels = 1)))
        assertNull(OutputSelection.target(emptyList(), track(44.1)))
    }

    @Test
    fun ratesOutsideTheRangeAreIgnored() {
        val e96 = entry(96.0, 24)
        val entries = listOf(e96, entry(1536.0, 24))

        assertEquals(e96, OutputSelection.target(entries, track(176.4)))
        assertEquals(e96, OutputSelection.target(entries, track(44.1), usbRate = 1_536_000))
        assertNull(OutputSelection.target(listOf(entry(1536.0, 24)), track(44.1)))
    }

    @Test
    fun floatEntriesAreNeverTargets() {
        val float = MixerEntry(96_000, 2, 3, PcmFormat.FLOAT, true)
        assertNull(OutputSelection.target(listOf(float), track(44.1)))
    }

    @Test
    fun planPrefersPassthroughOverTarget() {
        val e441 = entry(44.1, 24)
        val e96 = entry(96.0, 24)
        val entries = listOf(e441, e96)

        val passthrough = OutputSelection.plan(7, entries, track(44.1), usbRate = 96_000)
        assertEquals(OutputPlan(PcmFormat.I24_PACKED, 7, e441), passthrough)
        assertFalse(passthrough.engineResample)
        assertEquals(0, passthrough.fixedRate)

        assertEquals(
            OutputPlan(PcmFormat.I24_PACKED, 7, e96, engineResample = true, fixedRate = 96_000),
            OutputSelection.plan(7, entries, track(48.0)),
        )
        assertEquals(OutputPlan(PcmFormat.FLOAT, 7, null), OutputSelection.plan(7, entries, track(44.1, channels = 1)))
        assertEquals(OutputPlan(PcmFormat.FLOAT, 7, null), OutputSelection.plan(7, entries, null))
        assertEquals(OutputPlan.DEFAULT, OutputSelection.plan(null, entries, track(44.1)))
    }

    @Test
    fun usbResamplePlanFitsTracksOnTheSameEntry() {
        val e48 = entry(48.0, 24)
        val entries = listOf(e48, entry(96.0, 24))
        val applied = OutputSelection.plan(7, entries, track(44.1))
        assertEquals(e48, applied.mixer)
        assertTrue(applied.engineResample)

        // Same target by resampling.
        assertTrue(OutputSelection.fits(applied, entries, track(32.0)))
        // Its own entry is the applied one.
        assertTrue(OutputSelection.fits(applied, entries, track(48.0, bitDepth = 24)))
        // Own entry 96/24, and target 96.
        assertFalse(OutputSelection.fits(applied, entries, track(96.0)))
        assertFalse(OutputSelection.fits(applied, entries, track(88.2)))
        // No mono entry, and an unknown format.
        assertFalse(OutputSelection.fits(applied, entries, track(44.1, channels = 1)))
        assertFalse(OutputSelection.fits(applied, entries, null))
        // A changed setting moves the target.
        assertFalse(OutputSelection.fits(applied, entries, track(32.0), usbRate = 96_000))

        // A shallower own entry at the same rate is a different entry.
        val deep = listOf(entry(48.0, 16), e48, entry(96.0, 24))
        assertFalse(OutputSelection.fits(applied, deep, track(48.0, bitDepth = 16)))
        assertTrue(OutputSelection.fits(applied, deep, track(48.0, bitDepth = 24)))
    }

    @Test
    fun passthroughPlanKeepsTheExactMatchRule() {
        val e48 = entry(48.0, 24)
        val entries = listOf(e48)
        val applied = OutputPlan(PcmFormat.I24_PACKED, 7, e48)

        assertTrue(OutputSelection.fits(applied, entries, track(48.0, bitDepth = 24)))
        // Would resample into the same entry, but a passthrough stream follows the source.
        assertFalse(OutputSelection.fits(applied, entries, track(44.1)))
    }
}
