package app.rly3h.mirelia.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputRoutingTest {
    private val mixer = MixerEntry(96_000, 2, 3, PcmFormat.I32, bitPerfect = true)
    private val plan = OutputPlan(PcmFormat.I32, 7, mixer)

    /** A read-back that satisfies every bit-perfect condition for [plan]. */
    private fun info(
        sampleRate: Int = 96_000,
        channels: Int = 2,
        format: Int = PcmFormat.I32.aaudio,
        hwSampleRate: Int = 96_000,
        hwChannels: Int = 2,
        hwFormat: Int = PcmFormat.I32.aaudio,
    ) = OutputInfo(sampleRate, channels, format, hwSampleRate, hwChannels, hwFormat, 7)

    @Test
    fun classifyBitPerfectNeedsMatchingReadBack() {
        assertEquals(OutputPath.BIT_PERFECT, classify(plan, info()))

        // Stream format differs from the plan format.
        assertEquals(
            OutputPath.NATIVE_RATE,
            classify(plan, info(format = PcmFormat.FLOAT.aaudio, hwFormat = PcmFormat.FLOAT.aaudio)),
        )
        // Hardware format differs from the stream format.
        assertEquals(OutputPath.NATIVE_RATE, classify(plan, info(hwFormat = PcmFormat.I16.aaudio)))
        // Hardware channels differ from the stream channels.
        assertEquals(OutputPath.NATIVE_RATE, classify(plan, info(hwChannels = 6)))
        // Hardware rate differs from the stream rate.
        assertEquals(OutputPath.RESAMPLED, classify(plan, info(hwSampleRate = 48_000)))
    }

    @Test
    fun classifyNativeRateAndResampled() {
        val float = OutputPlan.DEFAULT
        val native = info(44_100, 2, PcmFormat.FLOAT.aaudio, 44_100, 2, PcmFormat.FLOAT.aaudio)
        assertEquals(OutputPath.NATIVE_RATE, classify(float, native))
        assertEquals(OutputPath.NATIVE_RATE, classify(null, native))

        val resampled = native.copy(hwSampleRate = 48_000)
        assertEquals(OutputPath.RESAMPLED, classify(float, resampled))
        assertEquals(OutputPath.RESAMPLED, classify(null, resampled))
    }

    @Test
    fun classifyNoneWithoutStream() {
        assertEquals(OutputPath.NONE, classify(null, null))
        assertEquals(OutputPath.NONE, classify(plan, null))
        assertEquals(OutputPath.NONE, classify(OutputPlan.DEFAULT, null))
    }

    @Test
    fun classifyPlanWithoutBitPerfectMixerIsNeverBitPerfect() {
        val floatInfo = info(format = PcmFormat.FLOAT.aaudio, hwFormat = PcmFormat.FLOAT.aaudio)
        assertEquals(OutputPath.NATIVE_RATE, classify(OutputPlan(PcmFormat.FLOAT, 7, null), floatInfo))

        val notBitPerfect = OutputPlan(PcmFormat.I32, 7, mixer.copy(bitPerfect = false))
        assertEquals(OutputPath.NATIVE_RATE, classify(notBitPerfect, info()))
    }

    @Test
    fun classifyEngineResampledSourceIsResampled() {
        val native = info(48_000, 2, PcmFormat.FLOAT.aaudio, 48_000, 2, PcmFormat.FLOAT.aaudio)
        assertEquals(OutputPath.RESAMPLED, classify(OutputPlan.DEFAULT, native, sourceRate = 44_100))
    }

    @Test
    fun classifySourceAtStreamAndHardwareRateIsNativeRate() {
        val native = info(48_000, 2, PcmFormat.FLOAT.aaudio, 48_000, 2, PcmFormat.FLOAT.aaudio)
        assertEquals(OutputPath.NATIVE_RATE, classify(OutputPlan.DEFAULT, native, sourceRate = 48_000))
    }

    @Test
    fun classifyWithoutSourceRateUsesStreamRate() {
        assertEquals(OutputPath.BIT_PERFECT, classify(plan, info(), sourceRate = 0))
        assertEquals(OutputPath.RESAMPLED, classify(plan, info(hwSampleRate = 48_000), sourceRate = 0))
        val native = info(44_100, 2, PcmFormat.FLOAT.aaudio, 44_100, 2, PcmFormat.FLOAT.aaudio)
        assertEquals(OutputPath.NATIVE_RATE, classify(OutputPlan.DEFAULT, native, sourceRate = 0))
    }

    private val i24Entry = MixerEntry(96_000, 2, 3, PcmFormat.I24_PACKED, bitPerfect = true)
    private val i24Info = info(format = PcmFormat.I24_PACKED.aaudio, hwFormat = PcmFormat.I24_PACKED.aaudio)
    private val resamplePlan = OutputPlan(PcmFormat.I24_PACKED, 7, i24Entry, engineResample = true, fixedRate = 96_000)

    @Test
    fun classifyResampledIntoBitPerfectEntryIsResampled() {
        assertEquals(OutputPath.RESAMPLED, classify(resamplePlan, i24Info, sourceRate = 44_100))
        // The rate is not known yet, so the path cannot be bit-perfect.
        assertEquals(OutputPath.NATIVE_RATE, classify(resamplePlan, i24Info, sourceRate = 0))
    }

    @Test
    fun classifyOwnEntryTrackOnResamplePlanIsBitPerfect() {
        assertEquals(OutputPath.BIT_PERFECT, classify(resamplePlan, i24Info, sourceRate = 96_000))

        val passthrough = OutputPlan(PcmFormat.I24_PACKED, 7, i24Entry)
        assertEquals(OutputPath.BIT_PERFECT, classify(passthrough, i24Info, sourceRate = 0))
        assertEquals(OutputPath.BIT_PERFECT, classify(passthrough, i24Info, sourceRate = 96_000))
        assertEquals(OutputPath.RESAMPLED, classify(passthrough, i24Info, sourceRate = 44_100))
    }

    @Test
    fun planDefaultsToNoEngineResample() {
        for (p in listOf(OutputPlan.DEFAULT, OutputPlan(PcmFormat.FLOAT, 7, null))) {
            assertEquals(false, p.engineResample)
            assertEquals(0, p.fixedRate)
        }
        assertEquals(OutputPrefs(0, 0, false, 0), OutputPrefs())
    }

    @Test
    fun defaultRoutingPlansFloatOnOsRoute() {
        val routing: OutputRouting = OutputRouting.Default
        assertEquals(OutputPlan.DEFAULT, routing.planFor("a.flac"))
        assertTrue(routing.fits(plan, "a.flac"))
        assertTrue(routing.apply(plan))
        routing.clear()
    }
}
