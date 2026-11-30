package app.rly3h.mirelia.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEngineRouteChangeTest {
    private class Rig {
        val api = FakeEngineApi()
        val routing = FakeOutputRouting(api.calls)
        val h = EngineHarness(api, routing)

        /** The device the route plans; the open device follows it only through a reopen. */
        var device = USB

        init {
            routing.plan = { OutputPlan(PcmFormat.FLOAT, device, null) }
        }

        fun mark() = api.calls.size

        fun after(mark: Int, vararg names: String) = api.calls.drop(mark).filter { it.name in names }

        /** Plays item 1 at 10 s on the DAC. */
        fun playOnDac(): Rig {
            h.run { setCurrent(item(1), 0, true) }
            h.scheduler.advanceBy(10_000)
            h.report(EngineState.PLAYING, 1, frame = 48_000 * 10, sampleRate = 48_000)
            return this
        }

        /** The DAC leaves the route. */
        fun unplug() {
            device = SPEAKER
        }

        /** R: the route callback. */
        fun routeChanged() = h.run { onOutputRouteChanged() }

        /** L: the stream's loss event, queued before the wake. */
        fun loseDevice() {
            api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, 1, 0, 1_000)
            api.wakeListener!!.invoke()
            h.scheduler.advanceBy(0)
        }

        fun opens() = api.calls("openDevice").size
    }

    @Test
    fun routeChangeReopensAtPositionAndResumes() {
        val r = Rig().playOnDac()
        r.unplug()
        val mark = r.mark()

        r.routeChanged()

        val seq = r.after(mark, "pause", "closeDevice", "setOutput", "openDevice", "load", "play")
        assertEquals(listOf("pause", "closeDevice", "setOutput", "openDevice", "load", "play"), seq.map { it.name })
        // The tail is cut, the new device is planned and the load starts at the known frame.
        assertEquals(false, seq[1].args[0])
        assertEquals(listOf<Any?>(PcmFormat.FLOAT.aaudio, SPEAKER), seq[2].args)
        assertEquals(listOf<Any?>(0, "/music/1.flac", 480_000L, 1L, false), seq[4].args)
        assertTrue(r.api.calls("seek").isEmpty())
        assertTrue(r.h.lastSnapshot.isPlaying)
        assertEquals(10_000L, r.h.lastSnapshot.positionMs)
        assertTrue(r.h.listener.log.isEmpty())
        assertNull(r.h.scheduler.pendingDelayMs("recovery"))
    }

    @Test
    fun routeChangeTwiceReopensOnce() {
        val r = Rig().playOnDac()
        r.unplug()

        r.routeChanged()
        r.routeChanged()

        assertEquals(2, r.opens())
        assertEquals(1, r.api.calls("closeDevice").size)
        assertTrue(r.h.lastSnapshot.isPlaying)
    }

    @Test
    fun routeChangeOnSameDeviceDoesNothing() {
        val r = Rig().playOnDac()
        val mark = r.mark()

        r.routeChanged()

        assertTrue(r.after(mark, "closeDevice", "openDevice", "load", "pause", "play").isEmpty())
        assertTrue(r.h.lastSnapshot.isPlaying)
    }

    @Test
    fun routeChangeOnDrainedReleasedOrRetryingSessionDoesNothing() {
        val reopening = listOf("closeDevice", "openDevice", "load")

        // Drained: the stream ran dry and the queue-end release is pending.
        val drained = Rig().playOnDac()
        drained.h.report(EngineState.IDLE, 1, frame = 48_000 * 200, totalFrames = 48_000 * 200)
        assertEquals(2_000L, drained.h.scheduler.pendingDelayMs("release"))
        drained.unplug()
        var mark = drained.mark()
        drained.routeChanged()
        assertTrue(drained.after(mark, *reopening.toTypedArray()).isEmpty())

        // Released by the idle timeout.
        val released = Rig().playOnDac()
        released.h.run { pause() }
        released.h.scheduler.advanceBy(15_000)
        assertFalse(released.api.deviceOpen)
        released.unplug()
        mark = released.mark()
        released.routeChanged()
        assertTrue(released.after(mark, *reopening.toTypedArray()).isEmpty())

        // Waiting for the recovery retry.
        val retrying = Rig().playOnDac()
        retrying.api.openResult = -8
        retrying.unplug()
        retrying.routeChanged()
        assertEquals(500L, retrying.h.scheduler.pendingDelayMs("recovery"))
        mark = retrying.mark()
        retrying.routeChanged()
        assertTrue(retrying.after(mark, *reopening.toTypedArray()).isEmpty())
        assertEquals(500L, retrying.h.scheduler.pendingDelayMs("recovery"))

        // No item at all.
        val none = Rig()
        none.routeChanged()
        assertTrue(none.api.calls("closeDevice").isEmpty())
    }

    @Test
    fun routeChangeReopenFailureRetriesThenReportsDeviceLost() {
        val r = Rig().playOnDac()
        r.unplug()
        r.api.openResult = -8

        r.routeChanged()

        assertEquals(2, r.opens())
        assertTrue(r.h.listener.log.isEmpty())
        assertEquals(500L, r.h.scheduler.pendingDelayMs("recovery"))
        assertFalse(r.h.lastSnapshot.isPlaying)

        r.h.scheduler.advanceBy(500)
        assertEquals(3, r.opens())
        assertEquals(listOf("error:1:-3"), r.h.listener.log)
        assertNull(r.h.scheduler.pendingDelayMs("recovery"))
        assertFalse(r.h.lastSnapshot.isPlaying)
        assertEquals(1, r.api.calls("play").size)
    }

    @Test
    fun deviceLostQueuedBeforeRouteReopenIsDropped() {
        val r = Rig().playOnDac()
        r.unplug()
        // The old stream queued its loss before the route callback ran.
        r.api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, 1, 0, 1_000)

        r.routeChanged()
        r.api.wakeListener!!.invoke()
        r.h.scheduler.advanceBy(0)

        assertEquals(2, r.opens())
        assertTrue(r.api.pendingEvents.isEmpty())
        assertTrue(r.h.lastSnapshot.isPlaying)
        assertTrue(r.h.listener.log.isEmpty())
    }

    @Test
    fun routeChangeAfterDeviceLostRecoveryDoesNothing() {
        val r = Rig().playOnDac()
        r.unplug()

        r.loseDevice()
        assertEquals(2, r.opens())
        val mark = r.mark()
        r.routeChanged()

        assertEquals(2, r.opens())
        assertTrue(r.after(mark, "closeDevice", "openDevice", "load").isEmpty())
        assertTrue(r.h.lastSnapshot.isPlaying)
    }

    @Test
    fun noisyPauseBeforeRouteChangeReopensWithoutPlaying() {
        val r = Rig().playOnDac()
        r.unplug()
        val mark = r.mark()

        r.api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, 1, 0, 1_000)
        r.h.run { pause() }
        r.routeChanged()
        r.api.wakeListener!!.invoke()
        r.h.scheduler.advanceBy(0)

        assertEquals(2, r.opens())
        assertTrue(r.after(mark, "play").isEmpty())
        assertFalse(r.h.lastSnapshot.isPlaying)
        assertTrue(r.api.deviceOpen)
        assertEquals(10_000L, r.h.lastSnapshot.positionMs)
        assertEquals(15_000L, r.h.scheduler.pendingDelayMs("release"))
    }

    @Test
    fun noisyPauseAfterRouteReopenPauses() {
        val r = Rig().playOnDac()
        r.unplug()

        r.routeChanged()
        assertTrue(r.h.lastSnapshot.isPlaying)
        val mark = r.mark()
        r.h.run { pause() }

        assertEquals(listOf("pause"), r.after(mark, "pause", "play", "closeDevice").map { it.name })
        assertFalse(r.h.lastSnapshot.isPlaying)
        assertEquals(2, r.opens())
        assertEquals(15_000L, r.h.scheduler.pendingDelayMs("release"))
    }

    @Test
    fun errorEventQueuedAtCloseIsStillReported() {
        val h = EngineHarness()
        h.run { setCurrent(item(1), 0, true) }
        h.api.pendingEvents += EngineEvent(EventKind.ERROR, 1, -7, 2_000)
        h.api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, 1, 0, 1_000)

        h.run { stop() }

        assertEquals(listOf("error:1:-7"), h.listener.log)
        assertTrue(h.api.pendingEvents.isEmpty())
    }

    @Test
    fun setCurrentOnLostDeviceRetriesAndPlays() {
        val h = EngineHarness()
        // Only the first open fails: the device is back at the retry.
        h.api.openResult = -3

        h.run { setCurrent(item(1), 5_000, true) }
        h.api.openResult = 0

        assertEquals(1, h.api.calls("openDevice").size)
        assertTrue(h.listener.log.isEmpty())
        assertEquals(500L, h.scheduler.pendingDelayMs("recovery"))
        assertFalse(h.lastSnapshot.isPlaying)
        assertEquals(1L, h.lastSnapshot.token)
        assertEquals(5_000L, h.lastSnapshot.positionMs)
        val stops = h.api.calls("stop").size

        h.scheduler.advanceBy(500)

        assertTrue(h.listener.log.isEmpty())
        assertEquals(stops, h.api.calls("stop").size)
        assertTrue(h.api.deviceOpen)
        assertTrue(h.lastSnapshot.isPlaying)
        // The rate of a new item is unknown, so the start is a seek after the load.
        assertEquals(listOf<Any?>(5L * 48_000), h.api.calls("seek").single().args)
        assertEquals(5_000L, h.lastSnapshot.positionMs)
        assertNull(h.scheduler.pendingDelayMs("recovery"))
    }

    @Test
    fun setCurrentOnLostDeviceKeepsItemForPlay() {
        val h = EngineHarness()
        h.api.openResult = -3

        h.run { setCurrent(item(1), 5_000, true) }
        h.scheduler.advanceBy(500)

        assertEquals(listOf("error:1:-3"), h.listener.log)
        assertEquals(2, h.api.calls("openDevice").size)
        assertFalse(h.lastSnapshot.isPlaying)
        assertEquals(1L, h.lastSnapshot.token)
        assertNull(h.scheduler.pendingDelayMs("recovery"))

        h.api.openResult = 0
        h.run { play() }

        assertTrue(h.api.deviceOpen)
        assertTrue(h.lastSnapshot.isPlaying)
        assertEquals(1L, h.api.calls("load").last().args[3])
        assertEquals(listOf("error:1:-3"), h.listener.log)
    }

    private companion object {
        const val SPEAKER = 2
        const val USB = 7
    }
}
