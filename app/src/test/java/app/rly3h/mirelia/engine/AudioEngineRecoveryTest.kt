package app.rly3h.mirelia.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEngineRecoveryTest {
    private fun playing(): EngineHarness {
        val h = EngineHarness()
        h.run { setCurrent(item(1), 0, true) }
        return h
    }

    private fun EngineHarness.loseDevice() {
        api.pendingEvents += EngineEvent(EventKind.DEVICE_LOST, 1, 0, 1_000)
        api.wakeListener!!.invoke()
        scheduler.advanceBy(0)
    }

    /** The calls that matter for recovery order, from call index [index] on. */
    private fun EngineHarness.sequenceAfter(index: Int) = api.calls.drop(index)
        .filter { it.name in setOf("pause", "closeDevice", "openDevice", "load", "play", "seek") }

    @Test
    fun deviceLostWhilePlayingReopensAndResumesAtPosition() {
        val h = playing()
        h.scheduler.advanceBy(10_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 10, sampleRate = 48_000)
        assertEquals(10_000L, h.lastSnapshot.positionMs)
        val mark = h.api.calls.size

        h.loseDevice()

        val seq = h.sequenceAfter(mark)
        assertEquals(listOf("pause", "closeDevice", "openDevice", "load", "play"), seq.map { it.name })
        // The stream is dead: it is cut, never played out, and the load starts at the frame.
        assertEquals(false, seq[1].args[0])
        assertEquals(listOf<Any?>(0, "/music/1.flac", 480_000L, 1L, false), seq[3].args)
        assertTrue(h.api.calls("seek").isEmpty())
        assertTrue(h.api.deviceOpen)
        assertTrue(h.lastSnapshot.isPlaying)
        assertEquals(10_000L, h.lastSnapshot.positionMs)
        assertTrue(h.listener.log.isEmpty())
        assertNull(h.scheduler.pendingDelayMs("recovery"))
        assertNull(h.scheduler.pendingDelayMs("release"))

        // Back on the normal path: the new stream's frame is believed again.
        h.callback()
        h.scheduler.advanceBy(3_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 13, sampleRate = 48_000)
        assertEquals(13_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun deviceLostWhilePausedReopensWithoutPlaying() {
        val h = playing()
        h.scheduler.advanceBy(10_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 10, sampleRate = 48_000)
        h.run { pause() }
        h.scheduler.advanceBy(1_000)
        val mark = h.api.calls.size

        h.loseDevice()

        val seq = h.sequenceAfter(mark)
        assertTrue(seq.none { it.name == "play" })
        assertEquals(480_000L, seq.single { it.name == "load" }.args[2])
        assertEquals("closeDevice", seq.first { it.name != "pause" }.name)
        assertTrue(h.api.deviceOpen)
        assertFalse(h.lastSnapshot.isPlaying)
        assertEquals(10_000L, h.lastSnapshot.positionMs)
        assertTrue(h.listener.log.isEmpty())
        // The reopened device is idle, so it carries the usual idle release.
        assertEquals(15_000L, h.scheduler.pendingDelayMs("release"))
    }

    @Test
    fun openFailureRetriesOnceThenReportsError() {
        val h = playing()
        h.api.openResult = -8
        h.loseDevice()

        assertEquals(2, h.api.calls("openDevice").size)
        assertTrue(h.listener.log.isEmpty())
        assertEquals(500L, h.scheduler.pendingDelayMs("recovery"))
        assertFalse(h.lastSnapshot.isPlaying)

        h.scheduler.advanceBy(499)
        assertEquals(2, h.api.calls("openDevice").size)
        h.scheduler.advanceBy(1)
        assertEquals(3, h.api.calls("openDevice").size)
        assertEquals(listOf("error:1:-3"), h.listener.log)
        assertNull(h.scheduler.pendingDelayMs("recovery"))
        assertFalse(h.lastSnapshot.isPlaying)
        assertTrue(h.api.calls("play").size == 1)

        // Stays paused, and no further retry follows.
        h.scheduler.advanceBy(60_000)
        assertEquals(3, h.api.calls("openDevice").size)
        assertEquals(listOf("error:1:-3"), h.listener.log)

        // A later play() reopens on the then current route.
        h.api.openResult = 0
        h.run { play() }
        assertTrue(h.api.deviceOpen)
        assertTrue(h.lastSnapshot.isPlaying)
    }

    @Test
    fun loadFailureRetriesAndRetrySucceedsResumes() {
        val h = playing()
        var failures = 1
        h.api.loadResult = { slot, _ -> if (slot == 0 && failures-- > 0) -7 else 0 }
        h.loseDevice()
        // A failed reload does not leave the device that this attempt opened.
        assertFalse(h.api.deviceOpen)
        assertTrue(h.listener.log.isEmpty())

        h.scheduler.advanceBy(500)
        assertTrue(h.api.deviceOpen)
        assertTrue(h.lastSnapshot.isPlaying)
        assertTrue(h.listener.log.isEmpty())
        // One close for the lost stream, one for the failed reload.
        assertEquals(2, h.api.calls("closeDevice").size)
    }

    @Test
    fun pauseDuringRetryWaitWinsOverResume() {
        val h = playing()
        h.api.openResult = -8
        h.loseDevice()
        h.api.openResult = 0

        // A becoming-noisy pause reaches the engine as an ordinary pause.
        h.run { pause() }
        assertNull(h.scheduler.pendingDelayMs("recovery"))
        h.scheduler.advanceBy(60_000)
        assertTrue(h.api.calls("play").size == 1)
        assertTrue(h.listener.log.isEmpty())
        assertFalse(h.lastSnapshot.isPlaying)

        // The stored position and item survive for the next play.
        h.run { play() }
        assertEquals(2, h.api.calls("play").size)
        assertTrue(h.lastSnapshot.isPlaying)
    }

    /** A device loss that fails to reopen, so that a retry is pending; the next open succeeds. */
    private fun waitingForRetry(): EngineHarness {
        val h = playing()
        h.api.openResult = -8
        h.loseDevice()
        h.api.openResult = 0
        assertEquals(500L, h.scheduler.pendingDelayMs("recovery"))
        return h
    }

    /** Runs [block] during the retry wait: no retry stays pending, and the 500 ms add no open or load. */
    private fun EngineHarness.assertRetryCancelledBy(block: EngineHarness.() -> Unit) {
        block()
        assertNull(scheduler.pendingDelayMs("recovery"))
        val opens = api.calls("openDevice").size
        val loads = api.calls("load").size

        scheduler.advanceBy(500)
        assertEquals(opens, api.calls("openDevice").size)
        assertEquals(loads, api.calls("load").size)
    }

    @Test
    fun stopDuringRetryWaitCancelsTheRetry() {
        val h = waitingForRetry()
        h.assertRetryCancelledBy { run { stop() } }
        assertEquals(2, h.api.calls("openDevice").size)
        assertTrue(h.listener.log.isEmpty())
        assertFalse(h.lastSnapshot.isPlaying)
    }

    @Test
    fun setCurrentDuringRetryWaitCancelsTheRetry() {
        val h = waitingForRetry()
        h.assertRetryCancelledBy { run { setCurrent(item(2), 0, true) } }
        // This call's own open and load, and no more.
        assertEquals(3, h.api.calls("openDevice").size)
        assertEquals(listOf(1L, 2L), h.api.calls("load").map { it.args[3] })
        assertTrue(h.lastSnapshot.isPlaying)
        assertTrue(h.listener.log.isEmpty())
    }

    @Test
    fun failingSetCurrentDuringRetryWaitCancelsTheRetry() {
        val h = waitingForRetry()
        h.api.loadResult = { _, _ -> -7 }
        h.assertRetryCancelledBy { run { setCurrent(item(2), 0, true) } }
        assertEquals(listOf("error:2:-7"), h.listener.log)
        assertEquals(3, h.api.calls("openDevice").size)
        assertFalse(h.lastSnapshot.isPlaying)
    }

    @Test
    fun skipToNextDuringRetryWaitCancelsTheRetry() {
        val h = playing()
        h.run { setNext(item(2)) }
        h.api.openResult = -8
        h.loseDevice()
        h.api.openResult = 0
        assertEquals(500L, h.scheduler.pendingDelayMs("recovery"))

        // The session is not active, so the skip falls back to a load of the item as Current.
        h.assertRetryCancelledBy { run { skipToNext(item(2), true) } }
        assertEquals(3, h.api.calls("openDevice").size)
        assertEquals(2L, h.api.calls("load").last { it.args[0] == 0 }.args[3])
        assertTrue(h.api.calls("skipToNext").isEmpty())
        assertTrue(h.lastSnapshot.isPlaying)
        assertTrue(h.listener.log.isEmpty())
    }

    @Test
    fun seekAndNextEditsDuringRetryWaitApplyToTheRetry() {
        val h = playing()
        h.api.openResult = -8
        h.loseDevice()
        h.api.openResult = 0
        h.run { seekTo(30_000) }
        h.run { setNext(item(2)) }
        assertTrue(h.api.calls("seek").isEmpty())

        h.scheduler.advanceBy(500)
        val loads = h.api.calls("load")
        assertEquals(1_440_000L, loads[loads.size - 2].args[2])
        assertEquals(listOf<Any?>(1, 2L), loads.last().args.slice(listOf(0, 3)))
        assertTrue(h.api.calls("seek").isEmpty())
        assertTrue(h.lastSnapshot.isPlaying)
        assertEquals(30_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun nextSlotRestoredAfterRecovery() {
        val h = playing()
        h.run { setNext(item(2)) }
        h.run { setNext(item(3)) }
        h.run { setNext(item(4)) }
        val mark = h.api.calls.size

        h.loseDevice()

        val loads = h.api.calls.drop(mark).filter { it.name == "load" }
        // Current first, then only the stored Next; replaced ones are not loaded again.
        assertEquals(listOf(0, 1), loads.map { it.args[0] })
        assertEquals(4L, loads[1].args[3])
        assertEquals(false, loads[1].args[4])
        assertTrue(h.listener.log.isEmpty())

        // The restored Next is a real Next: the engine moving into it is an advance.
        h.report(EngineState.PLAYING, 4, frame = 0, sampleRate = 48_000)
        assertEquals(listOf("advanced:4"), h.listener.log)
    }

    @Test
    fun deviceLostAfterDrainReleases() {
        val h = playing()
        h.report(EngineState.IDLE, 1)
        assertEquals(listOf("ended:1"), h.listener.log)

        h.loseDevice()

        assertEquals(listOf<Any?>(true), h.api.calls("closeDevice").map { it.args[0] })
        assertTrue(h.api.calls("pause").isEmpty())
        assertEquals(1, h.api.calls("openDevice").size)
        assertNull(h.scheduler.pendingDelayMs("recovery"))
        assertNull(h.scheduler.pendingDelayMs("release"))
        assertEquals(listOf("ended:1"), h.listener.log)
    }
}
