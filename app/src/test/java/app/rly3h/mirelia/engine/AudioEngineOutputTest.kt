package app.rly3h.mirelia.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scriptable [OutputRouting]. Its calls go into the [FakeEngineApi] list it is given, so the
 * order across both fakes can be asserted. Routing calls are named `planFor`, `fits`, `apply`
 * and `routing.clear`; the last is prefixed because the engine already records `clear(slot)`.
 */
class FakeOutputRouting(private val calls: MutableList<Call>) : OutputRouting {
    var plan: (path: String) -> OutputPlan = { OutputPlan.DEFAULT }
    var fitsResult: (applied: OutputPlan, path: String) -> Boolean = { _, _ -> true }
    var applyResult: (plan: OutputPlan) -> Boolean = { true }

    override fun planFor(path: String): OutputPlan {
        calls += Call("planFor", listOf(path))
        return plan(path)
    }

    override fun fits(applied: OutputPlan, path: String): Boolean {
        calls += Call("fits", listOf(applied, path))
        return fitsResult(applied, path)
    }

    override fun apply(plan: OutputPlan): Boolean {
        calls += Call("apply", listOf(plan))
        return applyResult(plan)
    }

    override fun clear() {
        calls += Call("routing.clear", emptyList())
    }
}

class AudioEngineOutputTest {
    private class Rig {
        val api = FakeEngineApi()
        val routing = FakeOutputRouting(api.calls)
        val h = EngineHarness(api, routing)

        fun mark() = api.calls.size

        /** The calls named [names] since [mark], in order. */
        fun after(mark: Int, vararg names: String) = api.calls.drop(mark).filter { it.name in names }

        fun routingClearsAfter(index: Int) = api.calls.drop(index).count { it.name == "routing.clear" }

        fun loseDevice() {
            api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, 1, 0, 1_000)
            api.wakeListener!!.invoke()
            h.scheduler.advanceBy(0)
        }

        /** The routing `clear` ran after the last device close. */
        fun assertClearedAfterLastClose() {
            val close = api.calls.indexOfLast { it.name == "closeDevice" }
            assertTrue(close >= 0)
            assertTrue(routingClearsAfter(close) > 0)
        }
    }

    private fun path(token: Long) = item(token).path

    private fun mixerPlan(rate: Int, device: Int = USB) =
        OutputPlan(PcmFormat.I24_PACKED, device, MixerEntry(rate, 2, 3, PcmFormat.I24_PACKED, true))

    private fun Rig.playFirst(plan: OutputPlan = OutputPlan.DEFAULT): Rig {
        routing.plan = { plan }
        h.run { setCurrent(item(1), 0, true) }
        return this
    }

    @Test
    fun defaultRoutingRequestsFloatOnOsRoute() {
        val h = EngineHarness()
        h.run { setCurrent(item(1), 0, true) }

        val seq = h.api.calls.filter { it.name in setOf("setOutput", "openDevice", "load") }
        assertEquals(listOf("setOutput", "openDevice", "load"), seq.map { it.name })
        assertEquals(listOf<Any?>(2, 0), seq[0].args)
    }

    @Test
    fun mixerPlanClosesAppliesSetsOutputThenOpens() {
        val r = Rig().playFirst()
        val mixer = mixerPlan(96_000)
        r.routing.plan = { if (it == path(2)) mixer else OutputPlan.DEFAULT }
        val mark = r.mark()

        r.h.run { setCurrent(item(2), 0, true) }

        val seq = r.after(mark, "closeDevice", "apply", "setOutput", "openDevice", "load")
        assertEquals(listOf("closeDevice", "apply", "setOutput", "openDevice", "load"), seq.map { it.name })
        assertEquals(listOf<Any?>(mixer), seq[1].args)
        assertEquals(listOf<Any?>(PcmFormat.I24_PACKED.aaudio, USB), seq[2].args)
        assertEquals(listOf<Any?>(0, path(2), 0L, 2L, false), seq[4].args)
        assertTrue(r.h.listener.log.isEmpty())
    }

    @Test
    fun fittingTrackKeepsOpenStream() {
        val a = mixerPlan(48_000)
        val b = mixerPlan(44_100)
        val r = Rig().playFirst(a)
        r.routing.plan = { b }
        r.routing.fitsResult = { _, _ -> true }
        val mark = r.mark()

        r.h.run { setCurrent(item(2), 0, true) }

        assertTrue(r.after(mark, "closeDevice", "apply", "setOutput", "openDevice").isEmpty())
        assertEquals(listOf<Any?>(a, path(2)), r.after(mark, "fits").single().args)
        assertEquals(2L, r.after(mark, "load").single().args[3])
        assertTrue(r.h.lastSnapshot.isPlaying)
    }

    @Test
    fun rateChangeOnMixerPathReopens() {
        val a = mixerPlan(48_000)
        val b = mixerPlan(44_100)
        val r = Rig().playFirst(a)
        r.routing.plan = { b }
        r.routing.fitsResult = { _, _ -> false }
        val mark = r.mark()

        r.h.run { setCurrent(item(2), 0, true) }

        val seq = r.after(mark, "closeDevice", "apply", "setOutput", "openDevice", "load")
        assertEquals(listOf("closeDevice", "apply", "setOutput", "openDevice", "load"), seq.map { it.name })
        assertEquals(listOf<Any?>(b), seq[1].args)

        // The reopened device carries the new plan, so the same plan again keeps it.
        val next = r.mark()
        r.h.run { setCurrent(item(3), 0, true) }
        assertTrue(r.after(next, "closeDevice", "setOutput", "openDevice").isEmpty())
    }

    @Test
    fun floatPlanRateChangeKeepsDevice() {
        val r = Rig().playFirst()
        r.routing.fitsResult = { _, _ -> false }
        r.api.sourceRate = 44_100
        val mark = r.mark()

        r.h.run { setCurrent(item(2), 0, true) }

        assertTrue(r.after(mark, "closeDevice", "apply", "setOutput", "openDevice", "fits").isEmpty())
        assertEquals(2L, r.after(mark, "load").single().args[3])
        assertTrue(r.api.deviceOpen)
    }

    @Test
    fun plannedReopenAfterDrainPlaysOutTail() {
        val r = Rig().playFirst()
        r.h.report(EngineState.IDLE, 1)
        assertEquals(listOf("ended:1"), r.h.listener.log)
        r.routing.plan = { if (it == path(2)) mixerPlan(96_000) else OutputPlan.DEFAULT }
        val mark = r.mark()

        r.h.run { setCurrent(item(2), 0, true) }

        assertEquals(listOf<Any?>(true), r.after(mark, "closeDevice").single().args)
    }

    @Test
    fun refusedMixerFallsBackToFloat() {
        val r = Rig()
        val mixer = mixerPlan(96_000)
        r.routing.applyResult = { it.mixer == null }

        r.playFirst(mixer)

        val seq = r.after(0, "apply", "setOutput", "openDevice")
        assertEquals(listOf("apply", "apply", "setOutput", "openDevice"), seq.map { it.name })
        assertEquals(listOf<Any?>(mixer), seq[0].args)
        assertEquals(listOf<Any?>(OutputPlan(PcmFormat.FLOAT, USB, null)), seq[1].args)
        assertEquals(listOf<Any?>(PcmFormat.FLOAT.aaudio, USB), seq[2].args)
        assertTrue(r.h.listener.log.isEmpty())
    }

    @Test
    fun integerOpenFailureFallsBackToFloatOnce() {
        val r = Rig()
        val mixer = mixerPlan(96_000)
        var loads = 0
        r.api.loadResult = { slot, _ -> if (slot == 0 && loads++ == 0) -7 else 0 }

        r.playFirst(mixer)

        val seq = r.after(0, "closeDevice", "apply", "setOutput", "openDevice", "load", "stop")
        assertEquals(
            listOf("apply", "setOutput", "openDevice", "load", "closeDevice", "apply", "setOutput", "openDevice", "load"),
            seq.map { it.name },
        )
        assertEquals(listOf<Any?>(mixer), seq[0].args)
        assertEquals(listOf<Any?>(OutputPlan(PcmFormat.FLOAT, USB, null)), seq[5].args)
        assertEquals(listOf<Any?>(PcmFormat.FLOAT.aaudio, USB), seq[6].args)
        assertTrue(r.h.listener.log.isEmpty())
        assertTrue(r.h.lastSnapshot.isPlaying)
        assertTrue(r.api.deviceOpen)
    }

    @Test
    fun integerFallbackFailureFailsCurrentOnce() {
        val r = Rig()
        var loads = 0
        r.api.loadResult = { slot, _ -> if (slot == 0) (if (loads++ == 0) -7 else -9) else 0 }

        r.playFirst(mixerPlan(96_000))

        assertEquals(2, r.api.calls("load").size)
        assertEquals(1, r.api.calls("stop").size)
        assertEquals(listOf("error:1:-9"), r.h.listener.log)
        assertFalse(r.api.deviceOpen)
        assertFalse(r.h.lastSnapshot.isPlaying)
        r.assertClearedAfterLastClose()
    }

    @Test
    fun loadFailureOnKeptStreamDoesNotReopen() {
        val a = mixerPlan(48_000)
        val r = Rig().playFirst(a)
        r.api.loadResult = { slot, p -> if (slot == 0 && p == path(2)) -7 else 0 }
        val mark = r.mark()

        r.h.run { setCurrent(item(2), 0, true) }

        assertTrue(r.after(mark, "apply", "setOutput", "openDevice").isEmpty())
        assertEquals(1, r.after(mark, "load").size)
        assertEquals(1, r.after(mark, "stop").size)
        assertEquals(1, r.after(mark, "closeDevice").size)
        assertEquals(listOf("error:2:-7"), r.h.listener.log)
    }

    @Test
    fun nextNotPreloadedWhenItDoesNotFitMixerPlan() {
        val a = mixerPlan(48_000)
        val r = Rig().playFirst(a)
        r.routing.fitsResult = { _, _ -> false }
        val mark = r.mark()

        r.h.run { setNext(item(2)) }

        assertTrue(r.after(mark, "load").isEmpty())
        assertEquals(listOf<Any?>(a, path(2)), r.after(mark, "fits").single().args)
        assertEquals(listOf("nextRejected:2"), r.h.listener.log)

        // The rejected Next is not kept: its turn loads it as Current, not as a skip.
        r.h.run { skipToNext(item(2), true) }
        assertTrue(r.api.calls("skipToNext").isEmpty())
        assertEquals(2L, r.after(mark, "load").single().args[3])
        assertEquals(listOf("nextRejected:2"), r.h.listener.log)
    }

    @Test
    fun reloadAfterDrainChecksNextFit() {
        val a = mixerPlan(48_000)
        val r = Rig().playFirst(a)
        r.h.run { setNext(item(2)) }
        assertEquals(1, r.api.calls("load").count { it.args[0] == 1 })
        r.h.report(EngineState.IDLE, 1)
        assertEquals(listOf("ended:1"), r.h.listener.log)
        r.routing.fitsResult = { _, _ -> false }
        val mark = r.mark()

        r.h.run { play() }

        assertEquals(listOf(0), r.after(mark, "load").map { it.args[0] })
        assertEquals(listOf<Any?>(a, path(2)), r.after(mark, "fits").single().args)
        assertEquals(listOf("ended:1", "nextRejected:2"), r.h.listener.log)
        assertTrue(r.h.lastSnapshot.isPlaying)
    }

    @Test
    fun deviceLossRecoveryReplansOutput() {
        val r = Rig().playFirst(mixerPlan(48_000))
        // The DAC is gone: the route that remains is the OS default.
        r.routing.plan = { OutputPlan.DEFAULT }
        val mark = r.mark()

        r.loseDevice()

        val seq = r.after(mark, "pause", "closeDevice", "apply", "setOutput", "openDevice", "load", "play")
        assertEquals(
            listOf("pause", "closeDevice", "apply", "setOutput", "openDevice", "load", "play"),
            seq.map { it.name },
        )
        assertEquals(listOf<Any?>(OutputPlan.DEFAULT), seq[2].args)
        assertEquals(listOf<Any?>(PcmFormat.FLOAT.aaudio, 0), seq[3].args)
        assertTrue(r.h.lastSnapshot.isPlaying)
        assertTrue(r.h.listener.log.isEmpty())
    }

    @Test
    fun recoveryRetryReplansOutput() {
        val a = mixerPlan(48_000)
        val b = mixerPlan(96_000)
        val c = OutputPlan.DEFAULT
        val r = Rig().playFirst(a)
        r.routing.plan = { b }
        r.api.openResult = -8

        r.loseDevice()

        assertEquals(500L, r.h.scheduler.pendingDelayMs("recovery"))
        val failedOpen = r.api.calls.indexOfLast { it.name == "openDevice" }
        // The wait leaves no mixer attributes behind; the retry applies its plan again.
        assertTrue(r.routingClearsAfter(failedOpen) > 0)
        r.routing.plan = { c }
        r.api.openResult = 0

        r.h.scheduler.advanceBy(500)

        assertEquals(listOf<Any?>(a, b, c), r.api.calls("apply").map { it.args[0] })
        assertEquals(PcmFormat.FLOAT.aaudio, r.api.calls("setOutput").last().args[0])
        assertTrue(r.api.deviceOpen)
        assertTrue(r.h.lastSnapshot.isPlaying)
        assertTrue(r.h.listener.log.isEmpty())
    }

    @Test
    fun skipToNextFallbackPlansOutput() {
        val r = Rig().playFirst()
        val mixer = mixerPlan(96_000)
        r.routing.plan = { if (it == path(2)) mixer else OutputPlan.DEFAULT }
        val mark = r.mark()

        r.h.run { skipToNext(item(2), true) }

        assertTrue(r.api.calls("skipToNext").isEmpty())
        val seq = r.after(mark, "closeDevice", "apply", "setOutput", "openDevice", "load")
        assertEquals(listOf("closeDevice", "apply", "setOutput", "openDevice", "load"), seq.map { it.name })
        assertEquals(listOf<Any?>(mixer), seq[1].args)
    }

    @Test
    fun resumeAfterReleaseReappliesMixerPlan() {
        val a = mixerPlan(48_000)
        val r = Rig().playFirst(a)
        r.h.run { pause() }
        r.h.scheduler.advanceBy(15_000)
        assertFalse(r.api.deviceOpen)
        assertEquals(1, r.api.calls("openDevice").size)
        val mark = r.mark()

        r.h.run { play() }

        val seq = r.after(mark, "apply", "setOutput", "openDevice", "load")
        assertEquals(listOf("apply", "setOutput", "openDevice", "load"), seq.map { it.name })
        assertEquals(listOf<Any?>(a), seq[0].args)
        assertEquals(1L, seq[3].args[3])
        assertEquals(2, r.api.calls("apply").size)
        assertTrue(r.h.lastSnapshot.isPlaying)
    }

    @Test
    fun releaseStopAndFailedLoadClearRouting() {
        val released = Rig().playFirst()
        released.h.run { pause() }
        released.h.scheduler.advanceBy(15_000)
        released.assertClearedAfterLastClose()

        val stopped = Rig().playFirst()
        stopped.h.run { stop() }
        stopped.assertClearedAfterLastClose()

        val failed = Rig()
        failed.api.loadResult = { _, _ -> -7 }
        failed.playFirst()
        assertEquals(listOf("error:1:-7"), failed.h.listener.log)
        failed.assertClearedAfterLastClose()

        // While the device is open nothing is cleared.
        val open = Rig().playFirst()
        assertEquals(0, open.routingClearsAfter(0))
    }

    @Test
    fun engineReleaseClearsRouting() {
        val r = Rig().playFirst()

        r.h.run { release() }

        val release = r.api.calls.indexOfLast { it.name == "release" }
        assertTrue(release >= 0)
        assertEquals(1, r.routingClearsAfter(release))
    }

    private companion object {
        const val USB = 7
    }
}
