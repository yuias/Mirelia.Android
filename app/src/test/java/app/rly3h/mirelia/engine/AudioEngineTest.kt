package app.rly3h.mirelia.engine

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One recorded [EngineApi] call. Tests filter by [name] and never assert the whole list. */
data class Call(val name: String, val args: List<Any?>)

/**
 * Scriptable [EngineApi]. It models the upstream behaviour the wrapper depends on:
 * - `load(Current)` fails until a device is open, and stores only the source rate: the
 *   published token and frame of the previous track stay.
 * - `play` sets Playing, `pause` sets Paused even over Idle.
 * - A seek's rebase, or a load's start frame, is published only by [renderCallback] while
 *   Playing; until then the old frame stays.
 * - `stop` and `closeDevice` reset the transport (Idle, token 0, frame 0, total -1) and keep
 *   the rate; `closeDevice` also closes the device.
 */
class FakeEngineApi : EngineApi {
    val calls = mutableListOf<Call>()
    var position = EnginePosition(EngineState.IDLE, 0, 0, 0, 0)
    val pendingEvents = mutableListOf<EngineEvent>()

    /** Source rate that `load(Current)` publishes. */
    var sourceRate = 48_000

    /** Result per load; 0 when null. */
    var loadResult: (slot: Int, path: String) -> Int = { _, _ -> 0 }
    var skipToNextResult = 0

    /** Result of `openDevice`; the device opens only when it is 0. */
    var openResult = 0
    var wakeListener: (() -> Unit)? = null
    var deviceOpen = false
        private set

    /** What [outputInfo] reports while the device is open. */
    var outputInfo: OutputInfo? = null

    /** Result of `setOutputRate`. */
    var outputRateResult = 0

    /** What `probeOutput` returns; null scripts a failed probe. */
    var probe: ProbedOutput? = ProbedOutput(48_000, 48_000)

    /** Frame the next [renderCallback] publishes, set by a seek or a load. */
    private var pendingFrame: Long? = null

    /** One render callback: applies a pending rebase, only while Playing. */
    fun renderCallback() {
        val frame = pendingFrame ?: return
        if (position.state == EngineState.PLAYING) {
            position = position.copy(frame = frame)
            pendingFrame = null
        }
    }

    /** Scripts a position directly, as if the engine had reached it. */
    fun script(position: EnginePosition) {
        this.position = position
        pendingFrame = null
    }

    private fun resetTransport() {
        position = EnginePosition(EngineState.IDLE, 0, 0, -1, position.sampleRate)
        pendingFrame = null
    }

    fun calls(name: String) = calls.filter { it.name == name }
    fun callNames() = calls.map { it.name }

    private fun record(name: String, vararg args: Any?) {
        calls += Call(name, args.toList())
    }

    override fun openDevice(): Int {
        record("openDevice")
        if (openResult == 0) deviceOpen = true
        return openResult
    }

    override fun closeDevice(playOutTail: Boolean) {
        record("closeDevice", playOutTail)
        deviceOpen = false
        resetTransport()
    }

    override fun load(slot: Int, path: String, startFrame: Long, token: Long, playOutTail: Boolean): Int {
        record("load", slot, path, startFrame, token, playOutTail)
        if (slot == 0 && !deviceOpen) return STATE_ERROR
        val result = loadResult(slot, path)
        if (result == 0 && slot == 0) {
            position = position.copy(sampleRate = sourceRate)
            pendingFrame = startFrame
        }
        return result
    }

    override fun clear(slot: Int): Int {
        record("clear", slot)
        return 0
    }

    override fun play(): Int {
        record("play")
        position = position.copy(state = EngineState.PLAYING)
        return 0
    }

    override fun pause(): Int {
        record("pause")
        position = position.copy(state = EngineState.PAUSED)
        return 0
    }

    override fun stop(): Int {
        record("stop")
        resetTransport()
        return 0
    }

    override fun seek(frame: Long): Int {
        record("seek", frame)
        pendingFrame = frame
        return 0
    }

    override fun skipToNext(): Int {
        record("skipToNext")
        return skipToNextResult
    }

    override fun setVolume(gain: Float): Int {
        record("setVolume", gain)
        return 0
    }

    override fun position(): EnginePosition {
        record("position")
        return position
    }

    override fun pollEvents(): List<EngineEvent> {
        record("pollEvents")
        val events = pendingEvents.toList()
        pendingEvents.clear()
        return events
    }

    override fun setOutput(format: Int, deviceId: Int): Int {
        record("setOutput", format, deviceId)
        return 0
    }

    override fun setOutputRate(rate: Int): Int {
        record("setOutputRate", rate)
        return outputRateResult
    }

    override fun probeOutput(deviceId: Int): ProbedOutput? {
        record("probeOutput", deviceId)
        return probe
    }

    override fun outputInfo(): OutputInfo? {
        record("outputInfo")
        return outputInfo.takeIf { deviceOpen }
    }

    override fun listenForWake(listener: (() -> Unit)?) {
        record("listenForWake", listener)
        wakeListener = listener
    }

    override fun release() {
        record("release")
    }

    companion object {
        const val STATE_ERROR = -8
    }
}

/** Virtual-time [EngineScheduler]: tasks run only when the test advances the clock. */
class VirtualScheduler : EngineScheduler {
    private class Task(val timeMs: Long, val seq: Long, val key: String?, val run: Runnable)

    private val tasks = mutableListOf<Task>()
    private var seq = 0L

    var nowMs = 0L
        private set

    override fun post(r: Runnable) {
        tasks += Task(nowMs, seq++, null, r)
    }

    override fun postDelayed(key: String, delayMs: Long, r: Runnable) {
        cancel(key)
        tasks += Task(nowMs + delayMs, seq++, key, r)
    }

    override fun cancel(key: String) {
        tasks.removeAll { it.key == key }
    }

    /** Delay left on the pending task with [key], or null when none is pending. */
    fun pendingDelayMs(key: String): Long? = tasks.firstOrNull { it.key == key }?.let { it.timeMs - nowMs }

    /** Runs every task due within [ms], in time order, then moves the clock to the end. */
    fun advanceBy(ms: Long) {
        val end = nowMs + ms
        while (true) {
            val task = tasks.filter { it.timeMs <= end }.minWithOrNull(compareBy({ it.timeMs }, { it.seq }))
                ?: break
            tasks.remove(task)
            nowMs = maxOf(nowMs, task.timeMs)
            task.run.run()
        }
        nowMs = end
    }
}

class RecordingListener : AudioEngine.Listener {
    /** Everything except snapshots, in call order, e.g. `advanced:2`. */
    val log = mutableListOf<String>()
    val snapshots = mutableListOf<PlaybackSnapshot>()

    /** Every status posted by `onOutput`; kept out of [log] so that it stays empty in other tests. */
    val outputs = mutableListOf<OutputStatus>()

    override fun onSnapshot(s: PlaybackSnapshot) {
        snapshots += s
    }

    override fun onAdvanced(token: Long) {
        log += "advanced:$token"
    }

    override fun onCurrentEnded(token: Long) {
        log += "ended:$token"
    }

    override fun onNextRejected(token: Long) {
        log += "nextRejected:$token"
    }

    override fun onError(token: Long, code: Int) {
        log += "error:$token:$code"
    }

    override fun onOutput(status: OutputStatus) {
        outputs += status
    }
}

/** An [AudioEngine] over the fakes. Call [run] after each engine call to execute it. */
class EngineHarness(val api: FakeEngineApi = FakeEngineApi(), routing: OutputRouting = OutputRouting.Default) {
    val scheduler = VirtualScheduler()
    val listener = RecordingListener()
    val engine = AudioEngine(api, scheduler, { scheduler.nowMs }, Executor { it.run() }, listener, routing)

    init {
        run()
    }

    fun run(block: AudioEngine.() -> Unit = {}) {
        engine.block()
        scheduler.advanceBy(0)
    }

    /** Lets the fake engine report a position, then wakes the wrapper through the native path. */
    fun report(
        state: EngineState,
        token: Long,
        frame: Long = 0,
        totalFrames: Long = 0,
        sampleRate: Int = api.position.sampleRate,
    ) {
        api.script(EnginePosition(state, token, frame, totalFrames, sampleRate))
        api.wakeListener!!.invoke()
        scheduler.advanceBy(0)
    }

    /** One render callback in the fake engine, then a wake. */
    fun callback() {
        api.renderCallback()
        api.wakeListener!!.invoke()
        scheduler.advanceBy(0)
    }

    val lastSnapshot get() = listener.snapshots.last()
}

fun item(token: Long, durationMs: Long = 200_000) = EngineItem(token, "/music/$token.flac", durationMs)

class AudioEngineTest {
    private fun playing(token: Long = 1, durationMs: Long = 200_000, startMs: Long = 0): EngineHarness {
        val h = EngineHarness()
        h.run { setCurrent(item(token, durationMs), startMs, true) }
        return h
    }

    @Test
    fun noWakeWhilePaused() {
        val h = playing()
        assertEquals(30_000L, h.scheduler.pendingDelayMs("wake"))
        h.run { pause() }
        assertNull(h.scheduler.pendingDelayMs("wake"))
        val h2 = EngineHarness()
        h2.run { setCurrent(item(1), 0, false) }
        assertNull(h2.scheduler.pendingDelayMs("wake"))
    }

    @Test
    fun wakeScheduledAtExpectedEnd() {
        val h = playing(durationMs = 20_000)
        assertEquals(20_300L, h.scheduler.pendingDelayMs("wake"))
        h.scheduler.advanceBy(5_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 5, sampleRate = 48_000)
        assertEquals(15_300L, h.scheduler.pendingDelayMs("wake"))
    }

    @Test
    fun wakeCappedAt30s() {
        assertEquals(30_000L, playing(durationMs = 600_000).scheduler.pendingDelayMs("wake"))
        assertEquals(30_000L, playing(durationMs = 0).scheduler.pendingDelayMs("wake"))
    }

    @Test
    fun pausedSeekKeepsTargetPositionDespiteStaleEngineFrame() {
        val h = playing()
        h.scheduler.advanceBy(10_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 10)
        assertEquals(10_000L, h.lastSnapshot.positionMs)
        h.run { pause() }
        assertEquals(10_000L, h.lastSnapshot.positionMs)

        h.run { seekTo(50_000) }
        // The engine still publishes the frame from before the seek.
        h.report(EngineState.PAUSED, 1, frame = 48_000 * 10)
        assertEquals(50_000L, h.lastSnapshot.positionMs)
        assertEquals(listOf(48_000L * 50), h.api.calls("seek").map { it.args[0] })

        // Playing again: the rebase has not landed, so the frame is still the old one.
        h.run { play() }
        assertEquals(10L * 48_000, h.api.position.frame)
        assertEquals(50_000L, h.lastSnapshot.positionMs)
        h.run { pause() }
        assertEquals(50_000L, h.lastSnapshot.positionMs)
        h.run { play() }

        // The first callback publishes the rebased frame, which is then believed.
        h.callback()
        assertEquals(50_000L, h.lastSnapshot.positionMs)
        h.scheduler.advanceBy(2_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 52)
        assertEquals(52_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun seekWhilePlayingThenPauseKeepsTargetUntilRebaseLands() {
        val h = playing(durationMs = 240_000)
        h.scheduler.advanceBy(10_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 10)
        h.run { seekTo(235_000) }
        h.run { pause() }
        assertEquals(235_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun drainedSameTokenReloadThenImmediatePauseKeepsStartPosition() {
        val h = playing(durationMs = 100_000)
        h.report(EngineState.IDLE, 1, frame = 48_000 * 100)
        h.run { play() }
        // The re-load keeps the old token and the end-of-track frame until a callback runs.
        assertEquals(48_000L * 100, h.api.position.frame)
        h.run { pause() }
        assertEquals(0L, h.lastSnapshot.positionMs)
    }

    @Test
    fun seekReconcilesFirstAndSeeksNothingOnUnseenDrain() {
        val h = playing()
        h.api.script(h.api.position.copy(state = EngineState.IDLE, token = 1))
        h.run { seekTo(5_000) }
        assertEquals(listOf("ended:1"), h.listener.log)
        assertTrue(h.api.calls("seek").isEmpty())
        assertEquals(5_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun publicCallsDoNothingUntilTheSchedulerRuns() {
        val h = EngineHarness()
        h.api.calls.clear()
        h.engine.setCurrent(item(1), 0, true)
        h.engine.pause()
        assertTrue(h.api.calls.isEmpty())
        h.scheduler.advanceBy(0)
        assertTrue(h.api.calls("load").isNotEmpty())
    }

    @Test
    fun fakeFollowsUpstreamDeviceRules() {
        val api = FakeEngineApi()
        assertEquals(FakeEngineApi.STATE_ERROR, api.load(0, "/music/1.flac", 0, 1, false))
        api.openDevice()
        assertEquals(0, api.load(0, "/music/1.flac", 0, 1, false))
        api.script(EnginePosition(EngineState.PLAYING, 1, 100, 200, 44_100))
        api.closeDevice(false)
        assertEquals(EnginePosition(EngineState.IDLE, 0, 0, -1, 44_100), api.position())
        assertEquals(FakeEngineApi.STATE_ERROR, api.load(0, "/music/1.flac", 0, 1, false))
    }

    @Test
    fun advanceDetectedFromPositionTokenWhenTrackStartedEventLost() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        assertEquals(1, h.api.calls("load").count { it.args[0] == 1 })
        h.report(EngineState.PLAYING, 2, frame = 4_800)
        assertEquals(listOf("advanced:2"), h.listener.log)
        assertEquals(2L, h.lastSnapshot.token)
        assertEquals(100L, h.lastSnapshot.positionMs)
    }

    @Test
    fun advanceDetectedWhileIdleBeforeEnd() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        h.report(EngineState.IDLE, 2)
        assertEquals(listOf("advanced:2", "ended:2"), h.listener.log)
    }

    @Test
    fun eventsSortedByTime() {
        val h = playing()
        h.api.pendingEvents += EngineEvent(EventKind.ERROR, 1, 30, 3_000)
        h.api.pendingEvents += EngineEvent(EventKind.ERROR, 1, 10, 1_000)
        h.api.pendingEvents += EngineEvent(EventKind.ERROR, 1, 20, 2_000)
        h.api.wakeListener!!.invoke()
        h.scheduler.advanceBy(0)
        assertEquals(listOf("error:1:10", "error:1:20", "error:1:30"), h.listener.log)
    }

    @Test
    fun tokenZeroIsNotTreatedAsEnded() {
        val h = playing()
        h.report(EngineState.PLAYING, 0, frame = 48_000 * 100, totalFrames = 48_000 * 200)
        assertTrue(h.listener.log.isEmpty())
        assertEquals(0L, h.lastSnapshot.positionMs)
        assertTrue(h.lastSnapshot.isPlaying)
    }

    @Test
    fun pauseReconcilesFirstAndKeepsUnseenDrain() {
        val h = playing()
        // The queue drained and no poll has seen it yet.
        h.api.script(h.api.position.copy(state = EngineState.IDLE, token = 1))
        h.run { pause() }
        assertEquals(listOf("ended:1"), h.listener.log)
        assertTrue(h.api.calls("pause").isEmpty())
        assertEquals(200_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun playOnDrainedSessionReloadsCurrent() {
        val h = playing(durationMs = 10_000)
        h.report(EngineState.IDLE, 1)
        assertEquals(listOf("ended:1"), h.listener.log)
        h.api.calls.clear()

        h.run { play() }
        // The stored position is the end of the item, so it restarts at 0.
        val load = h.api.calls("load").single()
        assertEquals(0, load.args[0])
        assertEquals(listOf<Any?>("/music/1.flac", 0L, 1L), load.args.subList(1, 4))
        assertEquals(listOf("load", "play"), h.api.callNames().filter { it == "load" || it == "play" })
        assertTrue(h.lastSnapshot.isPlaying)
    }

    @Test
    fun drainedPlayAfterSeekUsesStartFrameAndLoadsNext() {
        val h = playing(durationMs = 10_000)
        h.run { setNext(item(2)) }
        h.report(EngineState.IDLE, 1)
        h.api.calls.clear()

        h.run { seekTo(4_000) }
        h.run { play() }
        assertTrue(h.api.calls("seek").isEmpty())
        val loads = h.api.calls("load")
        assertEquals(0, loads[0].args[0])
        assertEquals(4_000L * 48, loads[0].args[2])
        assertEquals(1, loads[1].args[0])
        assertEquals(listOf("load", "load", "play"), h.api.callNames().filter { it in setOf("load", "play") })
    }

    @Test
    fun setNextOnDrainedSessionDoesNotLoadNext() {
        val h = playing()
        h.report(EngineState.IDLE, 1)
        h.api.calls.clear()
        h.run { setNext(item(2)) }
        assertTrue(h.api.calls("load").isEmpty())
        assertTrue(h.api.calls("clear").isEmpty())
    }

    @Test
    fun setNextReconcilesFirstAndDoesNotLoadOnUnseenDrain() {
        val h = playing()
        h.api.script(h.api.position.copy(state = EngineState.IDLE, token = 1))
        h.run { setNext(item(2)) }
        assertEquals(listOf("ended:1"), h.listener.log)
        assertTrue(h.api.calls("load").none { it.args[0] == 1 })
        assertTrue(h.api.calls("clear").isEmpty())
    }

    @Test
    fun drainedItemWithUnknownDurationRestartsAtZero() {
        val h = playing(durationMs = 0)
        h.report(EngineState.IDLE, 1, frame = 48_000 * 30, totalFrames = 48_000 * 30)
        h.api.calls.clear()
        h.run { play() }
        assertEquals(0L, h.api.calls("load").single().args[2])
    }

    @Test
    fun seekWhilePlayingKeepsTargetAndWakeDespiteStaleFrame() {
        val h = playing(durationMs = 100_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 10)
        h.run { seekTo(90_000) }
        // The fake stays Playing and still publishes the frame from before the seek.
        assertEquals(90_000L, h.lastSnapshot.positionMs)
        assertEquals(10_300L, h.scheduler.pendingDelayMs("wake"))
    }

    @Test
    fun drainedReloadKeepsStoredPositionDespiteStaleEndFrame() {
        val h = playing(durationMs = 100_000)
        h.report(EngineState.IDLE, 1, frame = 48_000 * 100)
        h.run { seekTo(20_000) }
        // The re-load keeps the old token and frame, and the fake's play() makes it Playing.
        h.api.script(h.api.position.copy(frame = 48_000 * 100))
        h.run { play() }
        assertEquals(20_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun nextLoadFailureReportsNextRejected() {
        val h = playing()
        h.api.loadResult = { slot, _ -> if (slot == 1) -2 else 0 }
        h.run { setNext(item(2)) }
        assertEquals(listOf("nextRejected:2"), h.listener.log)
        // No Next is kept: the same token showing up later is not an advance.
        h.report(EngineState.PLAYING, 2)
        assertEquals(listOf("nextRejected:2"), h.listener.log)
    }

    @Test
    fun skipToNextSkipsIntoPreloadedNextAndReportsAdvance() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        h.api.calls.clear()
        h.run { skipToNext(item(2), true) }

        assertEquals(1, h.api.calls("skipToNext").size)
        assertTrue(h.api.calls("load").isEmpty())
        assertEquals(listOf("advanced:2"), h.listener.log)
        assertEquals(2L, h.lastSnapshot.token)
        assertEquals(0L, h.lastSnapshot.positionMs)
        assertTrue(h.lastSnapshot.isPlaying)

        // The engine reaching the item later is not a second advance.
        h.report(EngineState.PLAYING, 2)
        assertEquals(listOf("advanced:2"), h.listener.log)
        // Next is consumed: a new one loads normally.
        h.api.calls.clear()
        h.run { setNext(item(3)) }
        assertEquals(1, h.api.calls("load").count { it.args[0] == 1 })
        assertTrue(h.api.calls("clear").isEmpty())
    }

    @Test
    fun skipToNextAfterUnseenAdvanceOnlyReportsTheAdvance() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        h.api.script(h.api.position.copy(state = EngineState.PLAYING, token = 2))
        h.api.calls.clear()
        h.run { skipToNext(item(2), true) }

        assertEquals(listOf("advanced:2"), h.listener.log)
        assertTrue(h.api.calls("skipToNext").isEmpty())
        assertTrue(h.api.calls("load").isEmpty())
    }

    @Test
    fun skipToNextLoadsCurrentWhenNextWasRejected() {
        val h = playing(token = 1)
        h.api.loadResult = { slot, _ -> if (slot == 1) -2 else 0 }
        h.run { setNext(item(2)) }
        h.api.loadResult = { _, _ -> 0 }
        h.api.calls.clear()
        h.run { skipToNext(item(2), true) }

        assertTrue(h.api.calls("skipToNext").isEmpty())
        assertEquals(listOf(listOf<Any?>(0, "/music/2.flac", 0L, 2L, false)), h.api.calls("load").map { it.args })
        assertEquals(2L, h.lastSnapshot.token)
        assertTrue(h.lastSnapshot.isPlaying)
    }

    @Test
    fun skipToNextWithEnoughTimeLeftSkips() {
        val h = playing(token = 1, durationMs = 20_000)
        h.run { setNext(item(2)) }
        h.scheduler.advanceBy(17_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 17, sampleRate = 48_000)
        h.api.calls.clear()
        h.run { skipToNext(item(2), true) }

        assertEquals(1, h.api.calls("skipToNext").size)
        assertTrue(h.api.calls("load").isEmpty())
    }

    @Test
    fun skipToNextInsideDecodeAheadWindowLoadsCurrent() {
        // Upstream ignores a skip once its worker has taken Next, so the old track would play on.
        val h = playing(token = 1, durationMs = 20_000)
        h.run { setNext(item(2)) }
        h.scheduler.advanceBy(18_000)
        h.report(EngineState.PLAYING, 1, frame = 48_000 * 18, sampleRate = 48_000)
        h.api.calls.clear()
        h.run { skipToNext(item(2), true) }

        assertTrue(h.api.calls("skipToNext").isEmpty())
        assertEquals(listOf(2L), h.api.calls("load").filter { it.args[0] == 0 }.map { it.args[3] })
        assertEquals(2L, h.lastSnapshot.token)
    }

    @Test
    fun skipToNextWithUnknownDurationLoadsCurrent() {
        val h = playing(token = 1, durationMs = 0)
        h.run { setNext(item(2, durationMs = 0)) }
        h.api.calls.clear()
        h.run { skipToNext(item(2, durationMs = 0), true) }

        assertTrue(h.api.calls("skipToNext").isEmpty())
        assertEquals(listOf(2L), h.api.calls("load").filter { it.args[0] == 0 }.map { it.args[3] })
    }

    @Test
    fun advanceIntoReplacedNextIsReported() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        h.run { setNext(item(3)) }
        // The worker had taken item 2 before the replacement; its token is published late.
        h.report(EngineState.PLAYING, 2, frame = 4_800)

        assertEquals(listOf("advanced:2"), h.listener.log)
        assertEquals(2L, h.lastSnapshot.token)
        // Item 3 stays the Next and still advances normally.
        h.report(EngineState.PLAYING, 3)
        assertEquals(listOf("advanced:2", "advanced:3"), h.listener.log)
    }

    @Test
    fun advanceIntoClearedNextIsReported() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        h.run { setNext(null) }
        h.report(EngineState.PLAYING, 2, frame = 4_800)

        assertEquals(listOf("advanced:2"), h.listener.log)
        assertEquals(2L, h.lastSnapshot.token)
    }

    @Test
    fun newCurrentLoadForgetsReplacedNext() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        h.run { setNext(item(3)) }
        h.run { setCurrent(item(4), 0, true) }
        h.report(EngineState.PLAYING, 2)
        assertTrue(h.listener.log.isEmpty())
    }

    @Test
    fun rateIsRelearnedAfterSkipSoReleasedPlayResumesWithStartFrame() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        h.run { skipToNext(item(2), true) }
        h.scheduler.advanceBy(10_000)
        h.report(EngineState.PLAYING, 2, frame = 44_100L * 10, sampleRate = 44_100)
        h.run { pause() }
        h.scheduler.advanceBy(15_000)
        assertTrue(h.api.calls("closeDevice").isNotEmpty())
        h.api.calls.clear()
        h.run { play() }

        val load = h.api.calls("load").single { it.args[0] == 0 }
        assertEquals(44_100L * 10, load.args[2])
        assertTrue(h.api.calls("seek").isEmpty())
    }

    @Test
    fun skipToNextLoadsCurrentWhenSkipFails() {
        val h = playing(token = 1)
        h.run { setNext(item(2)) }
        h.api.skipToNextResult = -1
        h.api.calls.clear()
        h.run { skipToNext(item(2), true) }

        assertEquals(1, h.api.calls("skipToNext").size)
        assertEquals(listOf(2L), h.api.calls("load").filter { it.args[0] == 0 }.map { it.args[3] })
        assertEquals(2L, h.lastSnapshot.token)
    }

    @Test
    fun skipToNextOnReleasedSessionLoadsCurrentWithGivenPlayIntent() {
        val h = playing(token = 1)
        h.run { pause() }
        h.run { setNext(item(2)) }
        h.scheduler.advanceBy(15_000)
        assertTrue(h.api.calls("closeDevice").isNotEmpty())
        h.api.calls.clear()
        h.run { skipToNext(item(2), false) }

        assertTrue(h.api.calls("skipToNext").isEmpty())
        assertEquals(listOf(2L), h.api.calls("load").filter { it.args[0] == 0 }.map { it.args[3] })
        assertEquals(2L, h.lastSnapshot.token)
        assertFalse(h.lastSnapshot.isPlaying)
        assertTrue(h.api.calls("play").isEmpty())
    }

    @Test
    fun newItemStartAtPositionLoadsThenSeeks() {
        val h = playing(startMs = 5_000)
        val names = h.api.callNames().filter { it == "load" || it == "seek" }
        assertEquals(listOf("load", "seek"), names)
        assertEquals(0L, h.api.calls("load").single().args[2])
        assertEquals(240_000L, h.api.calls("seek").single().args[0])
        assertEquals(5_000L, h.lastSnapshot.positionMs)
    }

    @Test
    fun wakePlannedFromTrustedPositionAfterLoad() {
        val h = EngineHarness()
        // The previous track's frame and total are still published after the load.
        h.api.script(EnginePosition(EngineState.PLAYING, 1, 48_000 * 99, 48_000 * 100, 48_000))
        h.run { setCurrent(item(2, durationMs = 20_000), 0, true) }
        assertEquals(20_300L, h.scheduler.pendingDelayMs("wake"))
        assertEquals(0L, h.lastSnapshot.positionMs)
    }

    @Test
    fun setCurrentWhileActiveCutsTail() {
        val h = playing(token = 1)
        h.run { setCurrent(item(2), 0, true) }
        val loads = h.api.calls("load")
        assertEquals(false, loads.last().args[4])
    }

    @Test
    fun setCurrentAfterDrainPlaysOutTail() {
        val h = playing(token = 1)
        h.report(EngineState.IDLE, 1)
        h.run { setCurrent(item(2), 0, true) }
        val loads = h.api.calls("load")
        assertEquals(1L, loads.first().args[3])
        assertEquals(false, loads.first().args[4])
        assertEquals(2L, loads.last().args[3])
        assertEquals(true, loads.last().args[4])
        // The session is active again, so the next load cuts.
        h.run { setCurrent(item(3), 0, true) }
        assertEquals(false, h.api.calls("load").last().args[4])
    }

    @Test
    fun loadNextNeverPlaysOutTail() {
        val h = playing()
        h.run { setNext(item(2)) }
        assertEquals(false, h.api.calls("load").last().args[4])
    }

    @Test
    fun failedCurrentLoadReportsErrorAndStopsEngine() {
        val h = EngineHarness()
        h.api.loadResult = { _, _ -> -7 }
        h.run { setCurrent(item(1), 0, true) }
        assertEquals(listOf("error:1:-7"), h.listener.log)
        assertEquals(1, h.api.calls("stop").size)
        assertTrue(!h.lastSnapshot.isPlaying)
    }

    @Test
    fun releaseDestroysEngineAndIgnoresLaterCalls() {
        val h = playing()
        h.run { release() }
        h.api.calls.clear()
        h.run { play() }
        assertTrue(h.api.calls.isEmpty())
        assertNull(h.api.wakeListener)
        assertNull(h.scheduler.pendingDelayMs("wake"))
    }

    @Test
    fun wakeAtExpectedEndDetectsDrain() {
        val h = playing(durationMs = 10_000)
        h.api.script(h.api.position.copy(state = EngineState.IDLE, token = 1))
        h.scheduler.advanceBy(10_300)
        assertEquals(listOf("ended:1"), h.listener.log)
        assertNull(h.scheduler.pendingDelayMs("wake"))
    }
}
