package app.rly3h.mirelia.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEngineResampleTest {
    private class Rig {
        val api = FakeEngineApi()
        val routing = FakeOutputRouting(api.calls)
        val h = EngineHarness(api, routing)

        fun mark() = api.calls.size

        fun after(mark: Int, vararg names: String) = api.calls.drop(mark).filter { it.name in names }

        fun play(token: Long, plan: OutputPlan, info: OutputInfo? = null, sourceRate: Int = 48_000) {
            routing.plan = { plan }
            api.outputInfo = info
            api.sourceRate = sourceRate
            h.run { setCurrent(item(token), 0, true) }
        }

        /** The engine reports [token] playing at [sampleRate], as after an advance. */
        fun reportPlaying(token: Long, sampleRate: Int, frame: Long = 0) =
            h.report(EngineState.PLAYING, token, frame = frame, sampleRate = sampleRate)

        fun statuses() = h.listener.outputs
    }

    /** The calls named [names] in order; open, close and load show only their name. */
    private fun seq(r: Rig, mark: Int, vararg names: String) =
        r.after(mark, *names).map { if (it.name in BARE) it.name else "${it.name}${it.args}" }

    @Test
    fun engineResamplePlanProbesAndRequestsHardwareRate() {
        val r = Rig()

        r.play(1, defaultResample)

        assertEquals(
            listOf(
                "apply[$defaultResample]", "probeOutput[0]", "setOutput[2, 0]", "setOutputRate[48000]",
                "openDevice", "load",
            ),
            seq(r, 0, "apply", "probeOutput", "setOutput", "setOutputRate", "openDevice", "load"),
        )
    }

    @Test
    fun fixedRatePlanRequestsItsRateWithoutProbe() {
        val r = Rig()
        val plan = defaultResample.copy(fixedRate = 96_000)

        r.play(1, plan)

        assertEquals(
            listOf(
                "apply[$plan]", "setOutput[2, 0]", "setOutputRate[96000]", "openDevice",
                "load",
            ),
            seq(r, 0, "apply", "probeOutput", "setOutput", "setOutputRate", "openDevice", "load"),
        )
    }

    @Test
    fun usbResamplePlanOpensTargetEntryAtItsRate() {
        val r = Rig()

        r.play(1, usbPlan)

        assertEquals(
            listOf(
                "apply[$usbPlan]", "setOutput[3, 7]", "setOutputRate[96000]", "openDevice",
                "load",
            ),
            seq(r, 0, "apply", "probeOutput", "setOutput", "setOutputRate", "openDevice", "load"),
        )
    }

    @Test
    fun usbResampleLoadFailureFallsBackToFloatFollowingSource() {
        val r = Rig()
        var loads = 0
        r.api.loadResult = { _, _ -> if (loads++ == 0) -7 else 0 }

        r.play(1, usbPlan)

        val float = OutputPlan(PcmFormat.FLOAT, USB, null)
        assertEquals(
            listOf(
                "apply[$usbPlan]", "setOutput[3, 7]", "setOutputRate[96000]", "openDevice", "load",
                "closeDevice", "apply[$float]", "setOutput[2, 7]", "setOutputRate[0]", "openDevice", "load",
            ),
            seq(
                r, 0, "apply", "probeOutput", "setOutput", "setOutputRate", "openDevice", "load", "closeDevice",
            ),
        )
        assertTrue(r.h.listener.log.isEmpty())
        assertEquals(2, r.api.calls("load").size)
        assertEquals(float, r.statuses().last().plan)
    }

    @Test
    fun refusedUsbResampleApplyFollowsSourceOnFloat() {
        val r = Rig()
        r.routing.applyResult = { it != usbPlan }
        val float = OutputPlan(PcmFormat.FLOAT, USB, null)

        r.play(1, usbPlan)

        assertEquals(
            listOf("apply[$usbPlan]", "apply[$float]", "setOutput[2, 7]", "setOutputRate[0]"),
            seq(r, 0, "apply", "probeOutput", "setOutput", "setOutputRate"),
        )
    }

    @Test
    fun probeWithoutHardwareRateUsesStreamRate() {
        val r = Rig()
        r.api.probe = ProbedOutput(44_100, 0)

        r.play(1, defaultResample)

        assertEquals(listOf("setOutputRate[44100]"), seq(r, 0, "setOutputRate"))
    }

    @Test
    fun failedProbeFollowsSource() {
        val r = Rig()
        r.api.probe = null

        r.play(1, defaultResample)

        assertEquals(listOf("setOutputRate[0]"), seq(r, 0, "setOutputRate"))
    }

    @Test
    fun plansWithoutEngineResampleRequestFollowSource() {
        val r = Rig()

        r.play(1, OutputPlan.DEFAULT)
        r.play(2, bitPerfectPlan)

        assertEquals(
            listOf("setOutputRate[0]", "openDevice", "setOutputRate[0]", "openDevice"),
            seq(r, 0, "setOutputRate", "openDevice"),
        )
        assertTrue(r.api.calls("probeOutput").isEmpty())
    }

    @Test
    fun failedRateRequestFailsTheOpenWithoutOpeningTheDevice() {
        val r = Rig()
        r.api.outputRateResult = -2

        r.play(1, defaultResample)

        assertTrue(r.api.calls("openDevice").isEmpty())
        assertEquals(listOf("error:1:-2"), r.h.listener.log)
    }

    @Test
    fun otherRateTrackKeepsEngineResampledDevice() {
        for (plan in listOf(defaultResample, usbPlan)) {
            val r = Rig()
            r.play(1, plan, sourceRate = 44_100)
            val mark = r.mark()

            r.api.sourceRate = 48_000
            r.h.run { setCurrent(item(2), 0, true) }

            assertTrue(r.after(mark, "closeDevice", "probeOutput", "openDevice").isEmpty())
            assertEquals(1, r.after(mark, "load").size)
            assertEquals(0, r.after(mark, "load").single().args[0])
        }
    }

    @Test
    fun fixedRateLoadFailureRetriesOnceFollowingSource() {
        val r = Rig()
        var loads = 0
        r.api.loadResult = { _, _ -> if (loads++ == 0) -7 else 0 }

        r.play(1, defaultResample)

        assertEquals(
            listOf(
                "apply[$defaultResample]", "probeOutput[0]", "setOutput[2, 0]", "setOutputRate[48000]", "openDevice",
                "load", "closeDevice", "apply[$defaultResample]", "setOutput[2, 0]", "setOutputRate[0]", "openDevice",
                "load",
            ),
            seq(r, 0, "apply", "probeOutput", "setOutput", "setOutputRate", "openDevice", "load", "closeDevice"),
        )
        assertTrue(r.h.listener.log.isEmpty())
        val mark = r.mark()

        // The plan stays applied at rate 0, so the next track neither reopens nor asks again.
        r.h.run { setCurrent(item(2), 0, true) }

        assertTrue(r.after(mark, "closeDevice", "setOutputRate", "openDevice", "probeOutput").isEmpty())
    }

    @Test
    fun fixedRateFallbackFailureFailsCurrentOnce() {
        val r = Rig()
        var loads = 0
        r.api.loadResult = { _, _ -> if (loads++ == 0) -7 else -9 }

        r.play(1, defaultResample)

        assertEquals(2, r.api.calls("load").size)
        assertEquals(1, r.api.calls("stop").size)
        assertEquals(listOf("error:1:-9"), r.h.listener.log)
    }

    @Test
    fun routeChangeWithNewProbedRateReopens() {
        val r = Rig()
        r.play(1, defaultResample)
        r.h.scheduler.advanceBy(10_000)
        r.reportPlaying(1, 48_000, frame = 480_000)
        r.api.probe = ProbedOutput(44_100, 44_100)
        val mark = r.mark()

        r.h.run { onOutputRouteChanged() }

        val calls = r.after(mark, "pause", "closeDevice", "setOutput", "setOutputRate", "openDevice", "load", "play")
        assertEquals(
            listOf("pause", "closeDevice", "setOutput", "setOutputRate", "openDevice", "load", "play"),
            calls.map { it.name },
        )
        assertEquals(listOf<Any?>(44_100), calls[3].args)
        assertEquals(listOf<Any?>(0, "/music/1.flac", 480_000L, 1L, false), calls[5].args)
        assertTrue(r.h.lastSnapshot.isPlaying)
        assertTrue(r.h.listener.log.isEmpty())
    }

    @Test
    fun routeChangeWithSameOrFailedProbeDoesNothing() {
        val r = Rig()
        r.play(1, defaultResample)
        r.reportPlaying(1, 48_000)
        for (probe in listOf(ProbedOutput(48_000, 48_000), null, ProbedOutput(0, 0))) {
            r.api.probe = probe
            val mark = r.mark()

            r.h.run { onOutputRouteChanged() }

            assertEquals(1, r.after(mark, "probeOutput").size)
            assertTrue(r.after(mark, "pause", "closeDevice", "openDevice").isEmpty())
        }
    }

    @Test
    fun routeChangeDoesNotProbeAfterFixedRateFallback() {
        val r = Rig()
        var loads = 0
        r.api.loadResult = { _, _ -> if (loads++ == 0) -7 else 0 }
        r.play(1, defaultResample)
        r.reportPlaying(1, 48_000)
        r.api.probe = ProbedOutput(44_100, 44_100)
        val mark = r.mark()

        r.h.run { onOutputRouteChanged() }

        assertTrue(r.after(mark, "probeOutput", "closeDevice", "openDevice").isEmpty())
    }

    @Test
    fun routeChangeNeverProbesFixedRatePlans() {
        for (plan in listOf(defaultResample.copy(fixedRate = 96_000), usbPlan)) {
            val r = Rig()
            r.play(1, plan)
            r.reportPlaying(1, 48_000)
            r.api.probe = ProbedOutput(44_100, 44_100)
            val mark = r.mark()

            r.h.run { onOutputRouteChanged() }

            assertTrue(r.after(mark, "probeOutput", "closeDevice", "openDevice").isEmpty())
        }
    }

    @Test
    fun pluginFailureIsNotReportedAsTrackError() {
        val r = Rig()
        r.play(1, defaultResample)

        r.api.pendingEvents += EngineEvent(EventKind.ERROR, 1, -11, 1_000)
        r.api.wakeListener!!.invoke()
        r.h.scheduler.advanceBy(0)
        assertTrue(r.h.listener.log.isEmpty())

        r.api.pendingEvents += EngineEvent(EventKind.ERROR, 1, -5, 2_000)
        r.api.wakeListener!!.invoke()
        r.h.scheduler.advanceBy(0)
        assertEquals(listOf("error:1:-5"), r.h.listener.log)
        r.h.listener.log.clear()

        // The drain after a close behaves the same way.
        r.api.pendingEvents += EngineEvent(EventKind.ERROR, 1, -11, 1_000)

        r.h.run { stop() }
        assertTrue(r.h.listener.log.isEmpty())

        r.play(2, defaultResample)
        r.api.pendingEvents += EngineEvent(EventKind.ERROR, 2, -5, 2_000)
        r.h.run { stop() }
        assertEquals(listOf("error:2:-5"), r.h.listener.log)
    }

    @Test
    fun statusCarriesSourceRate() {
        val r = Rig()

        r.play(1, defaultResample, floatInfo, sourceRate = 44_100)

        assertEquals(
            OutputStatus(OutputPath.RESAMPLED, defaultResample, floatInfo, sourceRate = 44_100),
            r.statuses().last(),
        )
    }

    @Test
    fun usbResampleStatusIsResampledAndTakesVolume() {
        val r = Rig()

        r.play(1, usbPlan, usbInfo, sourceRate = 44_100)

        assertEquals(OutputStatus(OutputPath.RESAMPLED, usbPlan, usbInfo, sourceRate = 44_100), r.statuses().last())
        val mark = r.mark()

        r.h.run { setVolume(0.2f) }

        assertEquals(listOf<Any?>(0.2f), r.after(mark, "setVolume").map { it.args.single() })
    }

    @Test
    fun followSourceStatusHasNoSourceRate() {
        val r = Rig()

        r.play(1, OutputPlan.DEFAULT, floatInfo, sourceRate = 44_100)

        assertEquals(OutputStatus(OutputPath.NATIVE_RATE, OutputPlan.DEFAULT, floatInfo), r.statuses().last())
    }

    @Test
    fun advanceIntoOtherRateRefreshesStatus() {
        val r = Rig()
        r.play(1, defaultResample, floatInfo, sourceRate = 44_100)
        r.h.run { setNext(item(2)) }
        val mark = r.mark()

        r.reportPlaying(2, 48_000)

        assertEquals(
            OutputStatus(OutputPath.NATIVE_RATE, defaultResample, floatInfo, sourceRate = 48_000),
            r.statuses().last(),
        )
        assertTrue(r.after(mark, "outputInfo", "openDevice").isEmpty())
    }

    @Test
    fun advanceIntoOwnEntryOnResamplePlanIsBitPerfect() {
        val r = Rig()
        r.play(1, usbPlan, usbInfo, sourceRate = 44_100)
        assertEquals(OutputPath.RESAMPLED, r.statuses().last().path)
        r.h.run { setNext(item(2)) }
        val mark = r.mark()

        r.reportPlaying(2, 96_000)

        assertEquals(OutputStatus(OutputPath.BIT_PERFECT, usbPlan, usbInfo, sourceRate = 96_000), r.statuses().last())
        assertTrue(r.after(mark, "outputInfo", "openDevice").isEmpty())

        r.h.run { setVolume(0.2f) }

        assertTrue(r.after(mark, "setVolume").isEmpty())
    }

    @Test
    fun duckedAdvanceIntoOwnEntryWaitsForUnityGain() {
        val r = Rig()
        r.play(1, usbPlan, usbInfo, sourceRate = 44_100)
        r.h.run { setVolume(0.2f) }
        assertEquals(1, r.api.calls("setVolume").size)
        r.h.run { setNext(item(2)) }
        val mark = r.mark()

        r.reportPlaying(2, 96_000)

        assertEquals(OutputStatus(OutputPath.NATIVE_RATE, usbPlan, usbInfo, sourceRate = 96_000), r.statuses().last())

        r.h.run { setVolume(1f) }

        assertEquals(listOf<Any?>(1f), r.after(mark, "setVolume").map { it.args.single() })
        assertEquals(OutputStatus(OutputPath.BIT_PERFECT, usbPlan, usbInfo, sourceRate = 96_000), r.statuses().last())
        assertTrue(r.after(mark, "outputInfo").isEmpty())
    }

    @Test
    fun volumeRightAfterSkipKeepsTheStatusSourceRate() {
        val r = Rig()
        r.play(1, usbPlan, usbInfo, sourceRate = 96_000)
        r.h.run { setNext(item(2)) }
        r.h.run { skipToNext(item(2), true) }
        assertEquals(OutputPath.BIT_PERFECT, r.statuses().last().path)

        // knownRate is 0 until the engine publishes the new track; the status must not lose its rate.
        r.h.run { setVolume(1f) }

        assertEquals(OutputStatus(OutputPath.BIT_PERFECT, usbPlan, usbInfo, sourceRate = 96_000), r.statuses().last())
    }

    @Test
    fun leavingOwnEntryAppliesStoredGainAgain() {
        val r = Rig()
        r.play(1, usbPlan, usbInfo, sourceRate = 96_000)
        assertEquals(OutputPath.BIT_PERFECT, r.statuses().last().path)
        r.h.run { setVolume(0.3f) }
        r.h.run { setNext(item(2)) }
        val mark = r.mark()

        r.reportPlaying(2, 44_100)

        assertEquals(OutputPath.RESAMPLED, r.statuses().last().path)
        assertEquals(listOf<Any?>(0.3f), r.after(mark, "setVolume").map { it.args.single() })
    }

    @Test
    fun nextOnUsbResamplePlanIsCheckedForFit() {
        val r = Rig()
        r.play(1, usbPlan, usbInfo)
        r.routing.fitsResult = { _, _ -> false }

        r.h.run { setNext(item(2)) }

        assertEquals(1, r.api.calls("fits").size)
        assertTrue(r.api.calls("load").none { it.args[0] == 1 })
        assertEquals(listOf("nextRejected:2"), r.h.listener.log)

        r.routing.fitsResult = { _, _ -> true }
        r.h.run { setNext(item(3)) }

        assertEquals(1, r.api.calls("load").count { it.args[0] == 1 })
    }

    @Test
    fun nextOnDefaultEngineResamplePlanSkipsFit() {
        val r = Rig()
        r.play(1, defaultResample, floatInfo)

        r.h.run { setNext(item(2)) }

        assertTrue(r.api.calls("fits").isEmpty())
        assertEquals(1, r.api.calls("load").count { it.args[0] == 1 })
    }

    private companion object {
        const val USB = 7
        val BARE = setOf("openDevice", "closeDevice", "load")
        val defaultResample = OutputPlan.DEFAULT.copy(engineResample = true)
        val usbEntry = MixerEntry(96_000, 2, 3, PcmFormat.I24_PACKED, true)
        val usbPlan = OutputPlan(PcmFormat.I24_PACKED, USB, usbEntry, engineResample = true, fixedRate = 96_000)
        val bitPerfectPlan = OutputPlan(PcmFormat.I24_PACKED, USB, usbEntry)
        val floatInfo = OutputInfo(48_000, 2, PcmFormat.FLOAT.aaudio, 48_000, 2, PcmFormat.FLOAT.aaudio, 0)
        val usbInfo =
            OutputInfo(96_000, 2, PcmFormat.I24_PACKED.aaudio, 96_000, 2, PcmFormat.I24_PACKED.aaudio, USB)
    }
}
