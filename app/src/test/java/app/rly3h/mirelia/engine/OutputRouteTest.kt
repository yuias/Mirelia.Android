package app.rly3h.mirelia.engine

import android.media.AudioFormat
import app.rly3h.mirelia.library.TagResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputRouteTest {
    private fun entry(rate: Int, format: PcmFormat, bitPerfect: Boolean, channels: Int = 2) =
        MixerEntry(rate, channels, if (channels == 1) 4 else 3, format, bitPerfect)

    private fun track(rate: Int = 44_100, channels: Int = 2, bitDepth: Int? = 16) =
        TrackFormat(rate, channels, bitDepth)

    private class FakeSource(
        var usb: Int? = 7,
        var entries: List<MixerEntry> = emptyList(),
        var setResult: Boolean = true,
    ) : AudioRouteSource {
        val sets = mutableListOf<Pair<Int, MixerEntry>>()
        val clears = mutableListOf<Int>()

        override fun usbMediaDeviceId() = usb
        override fun mixerEntries(deviceId: Int) = if (deviceId == usb) entries else emptyList()
        override fun setPreferred(deviceId: Int, entry: MixerEntry): Boolean {
            sets += deviceId to entry
            return setResult
        }

        override fun clearPreferred(deviceId: Int): Boolean {
            clears += deviceId
            return true
        }

        override fun setRouteListener(onChange: (() -> Unit)?) {}
    }

    private class FakeFormats(var format: TrackFormat? = null) : TrackFormatSource {
        var reads = 0
        override fun formatOf(path: String): TrackFormat? {
            reads++
            return format
        }
    }

    @Test
    fun choosePrefersBitPerfectOverDefault() {
        val defaultI16 = entry(44_100, PcmFormat.I16, bitPerfect = false)
        val bitPerfectI32 = entry(44_100, PcmFormat.I32, bitPerfect = true)

        // The tier ranks before the bit depth, so a deeper bit-perfect entry wins over an exact default one.
        assertEquals(bitPerfectI32, OutputSelection.choose(listOf(defaultI16, bitPerfectI32), track(bitDepth = 16)))
        assertEquals(defaultI16, OutputSelection.choose(listOf(defaultI16), track(bitDepth = 16)))
    }

    @Test
    fun chooseNeedsExactRateAndChannels() {
        val entries = listOf(
            entry(48_000, PcmFormat.I24_PACKED, bitPerfect = true),
            entry(44_100, PcmFormat.I24_PACKED, bitPerfect = true, channels = 1),
        )

        assertNull(OutputSelection.choose(entries, track(rate = 44_100, channels = 2)))
        assertNull(OutputSelection.choose(entries, track(rate = 96_000, channels = 2)))
        assertEquals(entries[0], OutputSelection.choose(entries, track(rate = 48_000, channels = 2)))
    }

    @Test
    fun choosePrefersSourceDepthThenDeepest() {
        val i16 = entry(44_100, PcmFormat.I16, bitPerfect = true)
        val i24 = entry(44_100, PcmFormat.I24_PACKED, bitPerfect = true)
        val i32 = entry(44_100, PcmFormat.I32, bitPerfect = true)

        assertEquals(i16, OutputSelection.choose(listOf(i32, i24, i16), track(bitDepth = 16)))
        assertEquals(i32, OutputSelection.choose(listOf(i24, i32), track(bitDepth = 16)))
        assertEquals(i24, OutputSelection.choose(listOf(i16, i32, i24), track(bitDepth = 24)))
        assertEquals(i32, OutputSelection.choose(listOf(i16, i32), track(bitDepth = 24)))
    }

    @Test
    fun lossySourceChoosesDeepest() {
        val entries = listOf(
            entry(44_100, PcmFormat.I16, bitPerfect = true),
            entry(44_100, PcmFormat.I32, bitPerfect = true),
            entry(44_100, PcmFormat.I24_PACKED, bitPerfect = true),
        )

        assertEquals(PcmFormat.I32, OutputSelection.choose(entries, track(bitDepth = null))?.format)
    }

    @Test
    fun floatAndUnknownEncodingsIgnored() {
        assertNull(OutputSelection.pcmFormatOf(AudioFormat.ENCODING_PCM_FLOAT))
        assertNull(OutputSelection.pcmFormatOf(AudioFormat.ENCODING_PCM_8BIT))
        assertNull(OutputSelection.pcmFormatOf(AudioFormat.ENCODING_AC3))
        assertEquals(PcmFormat.I16, OutputSelection.pcmFormatOf(AudioFormat.ENCODING_PCM_16BIT))
        assertEquals(PcmFormat.I24_PACKED, OutputSelection.pcmFormatOf(AudioFormat.ENCODING_PCM_24BIT_PACKED))
        assertEquals(PcmFormat.I32, OutputSelection.pcmFormatOf(AudioFormat.ENCODING_PCM_32BIT))

        // A FLOAT entry that reaches choose is never picked either.
        val float = entry(44_100, PcmFormat.FLOAT, bitPerfect = true)
        assertNull(OutputSelection.choose(listOf(float), track()))
    }

    @Test
    fun monoWithoutMonoEntryGivesNoMixer() {
        val stereo = entry(44_100, PcmFormat.I16, bitPerfect = true)
        val mono = entry(44_100, PcmFormat.I16, bitPerfect = true, channels = 1)

        assertNull(OutputSelection.choose(listOf(stereo), track(channels = 1)))
        assertEquals(mono, OutputSelection.choose(listOf(stereo, mono), track(channels = 1)))
    }

    @Test
    fun noUsbRouteGivesDefaultPlanWithoutTagRead() {
        val formats = FakeFormats(track())
        val controller = OutputRouteController(FakeSource(usb = null), formats)

        assertEquals(OutputPlan.DEFAULT, controller.planFor("/music/a.flac"))
        assertEquals(0, formats.reads)
    }

    @Test
    fun usbWithoutMatchingEntryResamplesIntoListedEntry() {
        val listed = entry(96_000, PcmFormat.I24_PACKED, bitPerfect = true)
        val source = FakeSource(entries = listOf(listed))

        // A known format with no exact match is resampled into the listed entry.
        assertEquals(
            OutputPlan(PcmFormat.I24_PACKED, 7, listed, engineResample = true, fixedRate = 96_000),
            OutputRouteController(source, FakeFormats(track())).planFor("/music/a.flac"),
        )
        // An unreadable format stays FLOAT without a mixer.
        assertEquals(
            OutputPlan(PcmFormat.FLOAT, 7, null),
            OutputRouteController(source, FakeFormats(null)).planFor("/music/a.flac"),
        )
    }

    @Test
    fun usbWithMatchingEntryPlansTheEntry() {
        val match = entry(44_100, PcmFormat.I24_PACKED, bitPerfect = true)
        val controller = OutputRouteController(FakeSource(entries = listOf(match)), FakeFormats(track()))

        assertEquals(OutputPlan(PcmFormat.I24_PACKED, 7, match), controller.planFor("/music/a.flac"))
    }

    @Test
    fun usbPlanUsesSavedRateAndBits() {
        val e48 = entry(48_000, PcmFormat.I24_PACKED, bitPerfect = true)
        val e96i16 = entry(96_000, PcmFormat.I16, bitPerfect = true)
        val e96i24 = entry(96_000, PcmFormat.I24_PACKED, bitPerfect = true)
        val source = FakeSource(entries = listOf(e48, e96i16, e96i24))
        var reads = 0
        var prefs = OutputPrefs(usbRate = 96_000, usbBits = 16)
        val controller = OutputRouteController(source, FakeFormats(track())) {
            reads++
            prefs
        }

        assertEquals(
            OutputPlan(PcmFormat.I16, 7, e96i16, engineResample = true, fixedRate = 96_000),
            controller.planFor("/music/a.flac"),
        )
        assertEquals(1, reads)

        prefs = OutputPrefs()
        assertEquals(
            OutputPlan(PcmFormat.I24_PACKED, 7, e48, engineResample = true, fixedRate = 48_000),
            controller.planFor("/music/a.flac"),
        )
        assertEquals(2, reads)
    }

    @Test
    fun fitsUsesSavedUsbPrefs() {
        val e48 = entry(48_000, PcmFormat.I24_PACKED, bitPerfect = true)
        val e96 = entry(96_000, PcmFormat.I24_PACKED, bitPerfect = true)
        val source = FakeSource(entries = listOf(e48, e96))
        val applied = OutputPlan(PcmFormat.I24_PACKED, 7, e48, engineResample = true, fixedRate = 48_000)
        val formats = FakeFormats(track(rate = 32_000))

        assertTrue(OutputRouteController(source, formats).fits(applied, "p"))
        assertFalse(OutputRouteController(source, formats) { OutputPrefs(usbRate = 96_000) }.fits(applied, "p"))
    }

    @Test
    fun defaultPlanFollowsOtherSwitchAndRate() {
        val everyUsbPref = OutputPrefs(usbRate = 96_000, usbBits = 24)
        fun plan(prefs: OutputPrefs) =
            OutputRouteController(FakeSource(usb = null), FakeFormats(track()), { prefs }).planFor("p")

        assertEquals(OutputPlan.DEFAULT, plan(everyUsbPref.copy(resampleOther = false, otherRate = 96_000)))
        assertEquals(
            OutputPlan.DEFAULT.copy(engineResample = true),
            plan(everyUsbPref.copy(resampleOther = true, otherRate = 0)),
        )
        assertEquals(
            OutputPlan.DEFAULT.copy(engineResample = true, fixedRate = 96_000),
            plan(everyUsbPref.copy(resampleOther = true, otherRate = 96_000)),
        )
    }

    @Test
    fun passthroughIgnoresPrefs() {
        val match = entry(44_100, PcmFormat.I24_PACKED, bitPerfect = true)
        val other = entry(96_000, PcmFormat.I16, bitPerfect = true)
        val prefs = OutputPrefs(usbRate = 96_000, usbBits = 16, resampleOther = true, otherRate = 192_000)
        val controller = OutputRouteController(FakeSource(entries = listOf(match, other)), FakeFormats(track())) { prefs }

        assertEquals(OutputPlan(PcmFormat.I24_PACKED, 7, match), controller.planFor("/music/a.flac"))
    }

    @Test
    fun shallowerSameRateTrackFits() {
        val i24 = entry(44_100, PcmFormat.I24_PACKED, bitPerfect = true)
        val i16 = entry(44_100, PcmFormat.I16, bitPerfect = true)
        val source = FakeSource(entries = listOf(i24, i16))
        val applied = OutputPlan(PcmFormat.I24_PACKED, 7, i24)

        // A 16-bit track would choose I16 (16 <= 24); a 24-bit track chooses the applied entry.
        assertTrue(OutputRouteController(source, FakeFormats(track(bitDepth = 16))).fits(applied, "p"))
        assertTrue(OutputRouteController(source, FakeFormats(track(bitDepth = 24))).fits(applied, "p"))
        assertTrue(OutputRouteController(source, FakeFormats(track(bitDepth = null))).fits(applied, "p"))
        // A FLOAT plan always fits.
        assertTrue(OutputRouteController(source, FakeFormats(null)).fits(OutputPlan(PcmFormat.FLOAT, 7, null), "p"))
    }

    @Test
    fun deeperOrRateChangedTrackDoesNotFit() {
        val i16 = entry(44_100, PcmFormat.I16, bitPerfect = true)
        val i24 = entry(44_100, PcmFormat.I24_PACKED, bitPerfect = true)
        val i24At96 = entry(96_000, PcmFormat.I24_PACKED, bitPerfect = true)
        val defaultI16 = entry(44_100, PcmFormat.I16, bitPerfect = false)
        val applied = OutputPlan(PcmFormat.I16, 7, i16)

        // The track chooses I24: deeper than the applied stream.
        assertFalse(
            OutputRouteController(FakeSource(entries = listOf(i16, i24)), FakeFormats(track(bitDepth = 24)))
                .fits(applied, "p"),
        )
        // The rate differs.
        assertFalse(
            OutputRouteController(FakeSource(entries = listOf(i16, i24At96)), FakeFormats(track(rate = 96_000)))
                .fits(applied, "p"),
        )
        // Same rate, channels and depth, but only a default entry: another tier than the applied one.
        assertFalse(
            OutputRouteController(FakeSource(entries = listOf(defaultI16)), FakeFormats(track()))
                .fits(applied, "p"),
        )
    }

    @Test
    fun unknownTrackFormatDoesNotFitMixerPlan() {
        val i16 = entry(44_100, PcmFormat.I16, bitPerfect = true)
        val controller = OutputRouteController(FakeSource(entries = listOf(i16)), FakeFormats(null))

        assertFalse(controller.fits(OutputPlan(PcmFormat.I16, 7, i16), "p"))
    }

    @Test
    fun applySetsAndRemembersDevice() {
        val i16 = entry(44_100, PcmFormat.I16, bitPerfect = true)
        val source = FakeSource()
        val controller = OutputRouteController(source, FakeFormats())

        assertTrue(controller.apply(OutputPlan(PcmFormat.I16, 7, i16)))
        assertEquals(listOf(7 to i16), source.sets)
        assertTrue(source.clears.isEmpty())

        // Another device clears the remembered one first.
        assertTrue(controller.apply(OutputPlan(PcmFormat.I16, 9, i16)))
        assertEquals(listOf(7), source.clears)
        assertEquals(listOf(7 to i16, 9 to i16), source.sets)

        controller.clear()
        assertEquals(listOf(7, 9), source.clears)
    }

    @Test
    fun applyWithoutMixerClearsRememberedDevice() {
        val i16 = entry(44_100, PcmFormat.I16, bitPerfect = true)
        val source = FakeSource()
        val controller = OutputRouteController(source, FakeFormats())
        controller.apply(OutputPlan(PcmFormat.I16, 7, i16))

        assertTrue(controller.apply(OutputPlan(PcmFormat.FLOAT, 7, null)))
        assertEquals(listOf(7), source.clears)

        // Nothing is remembered any more.
        assertTrue(controller.apply(OutputPlan.DEFAULT))
        assertEquals(listOf(7), source.clears)
    }

    @Test
    fun clearWithoutRememberedDeviceMakesNoPlatformCall() {
        val source = FakeSource()
        val controller = OutputRouteController(source, FakeFormats())

        controller.clear()
        assertTrue(controller.apply(OutputPlan.DEFAULT))

        assertTrue(source.clears.isEmpty())
        assertTrue(source.sets.isEmpty())
    }

    @Test
    fun refusedSetReturnsFalse() {
        val i16 = entry(44_100, PcmFormat.I16, bitPerfect = true)
        val source = FakeSource(setResult = false)
        val controller = OutputRouteController(source, FakeFormats())

        assertFalse(controller.apply(OutputPlan(PcmFormat.I16, 7, i16)))

        // A refused set remembers nothing, so there is nothing to clear.
        controller.clear()
        assertTrue(source.clears.isEmpty())
    }

    @Test
    fun trackFormatFromTagsNeedsRateAndChannels() {
        fun tags(sampleRate: Int, channels: Int, bitDepth: Int?) = TagResult(
            null, null, null, null, null, null, null, null, 1000, sampleRate, channels, bitDepth, false, null,
        )

        assertEquals(TrackFormat(96_000, 2, 24), tags(96_000, 2, 24).toTrackFormat())
        assertEquals(TrackFormat(44_100, 2, null), tags(44_100, 2, null).toTrackFormat())
        assertNull(tags(0, 2, 16).toTrackFormat())
        assertNull(tags(44_100, 0, 16).toTrackFormat())
    }
}
