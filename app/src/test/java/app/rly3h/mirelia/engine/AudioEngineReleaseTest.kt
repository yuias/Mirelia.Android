package app.rly3h.mirelia.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEngineReleaseTest {
    private fun playing(token: Long = 1, durationMs: Long = 200_000): EngineHarness {
        val h = EngineHarness()
        h.run { setCurrent(item(token, durationMs), 0, true) }
        return h
    }

    /** A track that drained on its own: the wrapper is `DRAINED` with its release pending. */
    private fun drained(durationMs: Long = 10_000): EngineHarness {
        val h = playing(durationMs = durationMs)
        h.report(EngineState.IDLE, 1)
        assertEquals(listOf("ended:1"), h.listener.log)
        return h
    }

    private fun EngineHarness.closes() = api.calls("closeDevice").map { it.args[0] }

    @Test
    fun idleReleaseClosesDeviceAfter15s() {
        val h = playing()
        h.run { pause() }
        assertEquals(15_000L, h.scheduler.pendingDelayMs("release"))
        h.scheduler.advanceBy(14_999)
        assertTrue(h.api.calls("closeDevice").isEmpty())
        h.scheduler.advanceBy(1)
        assertEquals(1, h.api.calls("closeDevice").size)
        assertTrue(!h.api.deviceOpen)
        assertNull(h.scheduler.pendingDelayMs("release"))
    }

    @Test
    fun drainKeepsDeviceForTailThenReleasesAfter2s() {
        val h = drained()
        assertTrue(h.api.calls("closeDevice").isEmpty())
        assertEquals(2_000L, h.scheduler.pendingDelayMs("release"))
        h.scheduler.advanceBy(1_999)
        assertTrue(h.api.calls("closeDevice").isEmpty())
        h.scheduler.advanceBy(1)
        assertEquals(1, h.api.calls("closeDevice").size)
    }

    @Test
    fun setCurrentAfterDrainCancelsPendingRelease() {
        val h = drained()
        h.run { setCurrent(item(2), 0, true) }
        assertNull(h.scheduler.pendingDelayMs("release"))
        h.scheduler.advanceBy(60_000)
        assertTrue(h.api.calls("closeDevice").isEmpty())
        // The device stayed open, so no reopen was needed.
        assertEquals(1, h.api.calls("openDevice").size)
    }

    @Test
    fun playAfterDrainCancelsPendingRelease() {
        val h = drained()
        h.run { play() }
        assertNull(h.scheduler.pendingDelayMs("release"))
        h.scheduler.advanceBy(60_000)
        assertTrue(h.api.calls("closeDevice").isEmpty())
    }

    @Test
    fun playBeforeIdleReleaseCancelsIt() {
        val h = playing()
        h.run { pause() }
        h.scheduler.advanceBy(10_000)
        h.run { play() }
        assertNull(h.scheduler.pendingDelayMs("release"))
        h.scheduler.advanceBy(60_000)
        assertTrue(h.api.calls("closeDevice").isEmpty())
    }

    @Test
    fun pauseOnDrainedSessionKeepsTheShortRelease() {
        val h = drained()
        h.scheduler.advanceBy(500)
        h.run { pause() }
        assertEquals(1_500L, h.scheduler.pendingDelayMs("release"))
    }

    @Test
    fun playAfterReleaseReopensAndRestoresPosition() {
        val h = playing()
        h.scheduler.advanceBy(10_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 10)
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        assertEquals(1, h.api.calls("closeDevice").size)
        assertEquals(10_000L, h.lastSnapshot.positionMs)
        h.api.calls.clear()

        h.run { play() }
        val names = h.api.callNames().filter { it in setOf("openDevice", "load", "seek", "play") }
        assertEquals(listOf("openDevice", "load", "play"), names)
        assertTrue(h.api.deviceOpen)
        assertTrue(h.lastSnapshot.isPlaying)
        assertEquals(10_000L, h.lastSnapshot.positionMs)

        // The re-load is anchored like any load: a stale end frame is not believed.
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 100)
        assertEquals(10_000L, h.lastSnapshot.positionMs)
        h.callback()
        h.scheduler.advanceBy(1_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 11)
        assertEquals(11_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun resumeUsesStartFrameWhenRateKnown() {
        val h = playing()
        h.scheduler.advanceBy(7_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 7)
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        h.api.calls.clear()

        h.run { play() }
        val load = h.api.calls("load").single()
        assertEquals(0, load.args[0])
        assertEquals(7_000L * 48_000 / 1000, load.args[2])
        assertTrue(h.api.calls("seek").isEmpty())
    }

    @Test
    fun resumeLoadsNextBeforePlay() {
        val h = playing()
        h.run { setNext(item(2)) }
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        h.api.calls.clear()

        h.run { play() }
        val slots = h.api.calls("load").map { it.args[0] }
        assertEquals(listOf(0, 1), slots)
        assertEquals(
            listOf("openDevice", "load", "load", "play"),
            h.api.callNames().filter { it in setOf("openDevice", "load", "play") },
        )
    }

    @Test
    fun seekWhileReleasedOnlyStoresPosition() {
        val h = playing()
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        h.api.calls.clear()

        h.run { seekTo(42_000) }
        h.run { setNext(item(2)) }
        assertTrue(h.api.calls("seek").isEmpty())
        assertTrue(h.api.calls("load").isEmpty())
        assertTrue(h.api.calls("openDevice").isEmpty())
        assertEquals(42_000L, h.lastSnapshot.positionMs)

        h.run { play() }
        val loads = h.api.calls("load")
        assertEquals(42_000L * 48, loads[0].args[2])
        assertEquals(1, loads[1].args[0])
        assertTrue(h.api.calls("seek").isEmpty())
    }

    @Test
    fun pauseWhileReleasedDoesNotReopenOrReschedule() {
        val h = playing()
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        h.api.calls.clear()
        h.run { pause() }
        assertNull(h.scheduler.pendingDelayMs("release"))
        assertTrue(h.api.calls("pause").isEmpty())
        assertTrue(h.api.calls("closeDevice").isEmpty())
    }

    @Test
    fun playAfterDrainReleaseRestartsAtZero() {
        val h = drained()
        h.scheduler.advanceBy(2_000)
        h.api.calls.clear()
        h.run { play() }
        assertEquals(listOf("openDevice", "load", "play"), h.api.callNames().filter { it in setOf("openDevice", "load", "play") })
        assertEquals(0L, h.api.calls("load").single().args[2])
        // The session was released, so the re-load has no tail to play out.
        assertEquals(false, h.api.calls("load").single().args[4])
    }

    @Test
    fun setCurrentAfterReleaseReopensDevice() {
        val h = playing()
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        h.run { setCurrent(item(2), 0, true) }
        assertEquals(2, h.api.calls("openDevice").size)
        assertEquals(2L, h.lastSnapshot.token)
        assertTrue(h.lastSnapshot.isPlaying)
    }

    @Test
    fun failedResumeLoadClosesTheDeviceItOpened() {
        val h = playing()
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        h.api.loadResult = { _, _ -> -7 }
        h.run { play() }
        assertTrue(!h.api.deviceOpen)
        assertEquals(listOf<Any?>(false, false), h.closes())
        assertEquals(listOf("error:1:-7"), h.listener.log)
        // Still released, so a later play can retry.
        h.api.loadResult = { _, _ -> 0 }
        h.run { play() }
        assertTrue(h.api.deviceOpen)
        assertTrue(h.lastSnapshot.isPlaying)
    }

    @Test
    fun stopReleasesImmediately() {
        val h = playing()
        h.run { stop() }
        assertEquals(listOf<Any?>(false), h.closes())
        assertTrue(!h.api.deviceOpen)
        // Nothing to resume after a stop.
        h.api.calls.clear()
        h.run { play() }
        assertTrue(h.api.calls("load").isEmpty())
        assertTrue(h.api.calls("openDevice").isEmpty())
    }

    @Test
    fun stopAfterPauseCancelsIdleRelease() {
        val h = playing()
        h.run { pause() }
        h.run { stop() }
        h.scheduler.advanceBy(60_000)
        assertEquals(listOf<Any?>(false), h.closes())
    }

    @Test
    fun stopAfterDrainCutsTail() {
        val h = drained()
        h.run { stop() }
        assertEquals(listOf<Any?>(false), h.closes())
        // The pending release was cancelled, so it does not close again.
        h.scheduler.advanceBy(60_000)
        assertEquals(listOf<Any?>(false), h.closes())
    }

    @Test
    fun drainReleasePlaysOutTail() {
        val h = drained()
        h.scheduler.advanceBy(2_000)
        assertEquals(listOf<Any?>(true), h.closes())
    }

    @Test
    fun idleReleaseCutsTail() {
        val h = playing()
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        assertEquals(listOf<Any?>(false), h.closes())
    }

    @Test
    fun deviceLostOnDrainedSessionReleasesWithTail() {
        val h = drained()
        h.api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, 1, 0, 1_000)
        h.api.wakeListener!!.invoke()
        h.scheduler.advanceBy(0)
        assertEquals(listOf<Any?>(true), h.closes())
        assertTrue(h.api.calls("pause").isEmpty())
        assertEquals(listOf("ended:1"), h.listener.log)
        assertNull(h.scheduler.pendingDelayMs("release"))
        h.scheduler.advanceBy(60_000)
        assertEquals(1, h.api.calls("closeDevice").size)
    }

    @Test
    fun wrapperReleaseCancelsPendingRelease() {
        val h = playing()
        h.run { pause() }
        h.run { release() }
        assertNull(h.scheduler.pendingDelayMs("release"))
        h.scheduler.advanceBy(60_000)
        assertTrue(h.api.calls("closeDevice").isEmpty())
    }

    @Test
    fun failedSetCurrentWhilePlayingClosesDevice() {
        val h = playing()
        h.api.loadResult = { _, _ -> -7 }
        h.run { setCurrent(item(2), 0, true) }
        assertEquals(listOf("error:2:-7"), h.listener.log)
        assertTrue(!h.api.deviceOpen)
        h.scheduler.advanceBy(60_000)
        assertEquals(listOf<Any?>(false), h.closes())
    }

    @Test
    fun failedSetCurrentWithPendingReleaseClosesOnce() {
        val h = playing()
        h.run { pause() }
        h.api.loadResult = { _, _ -> -7 }
        h.run { setCurrent(item(2), 0, true) }
        h.scheduler.advanceBy(60_000)
        assertEquals(listOf<Any?>(false), h.closes())
        assertNull(h.scheduler.pendingDelayMs("release"))
    }

    @Test
    fun failedSetCurrentAfterDrainClosesOnceWithTail() {
        val h = drained()
        h.api.loadResult = { _, _ -> -7 }
        h.run { setCurrent(item(2), 0, true) }
        h.scheduler.advanceBy(60_000)
        assertEquals(listOf<Any?>(true), h.closes())
    }

    @Test
    fun setCurrentWithoutPlayReleasesAfter15s() {
        val h = EngineHarness()
        h.run { setCurrent(item(1), 0, false) }
        h.scheduler.advanceBy(14_999)
        assertTrue(h.api.calls("closeDevice").isEmpty())
        h.scheduler.advanceBy(1)
        assertEquals(listOf<Any?>(false), h.closes())
    }

    @Test
    fun deviceLostWhileActiveReleasesAtOnceAndPlayReopens() {
        val h = playing()
        h.api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, 1, 0, 1_000)
        h.api.wakeListener!!.invoke()
        h.scheduler.advanceBy(0)
        assertEquals(listOf<Any?>(false), h.closes())
        assertNull(h.scheduler.pendingDelayMs("release"))

        val opensBefore = h.api.calls("openDevice").size
        val loadsBefore = h.api.calls("load").size
        h.run { play() }
        assertEquals(opensBefore + 1, h.api.calls("openDevice").size)
        assertEquals(loadsBefore + 1, h.api.calls("load").size)
        assertEquals("play", h.api.calls.last { it.name in setOf("play", "load", "openDevice") }.name)
    }
}
