package app.rly3h.mirelia.engine

/** The engine calls [AudioEngine] makes; `NativeEngine`-backed in production, a fake in tests. */
interface EngineApi {
    fun openDevice(): Int
    fun closeDevice(playOutTail: Boolean)
    fun load(slot: Int, path: String, startFrame: Long, token: Long, playOutTail: Boolean): Int
    fun clear(slot: Int): Int
    fun play(): Int
    fun pause(): Int
    fun stop(): Int
    fun seek(frame: Long): Int
    fun skipToNext(): Int
    fun setVolume(gain: Float): Int
    fun position(): EnginePosition
    fun pollEvents(): List<EngineEvent>

    /** AAudio format code; see `NativeEngine.setOutput`. */
    fun setOutput(format: Int, deviceId: Int): Int

    /** Null when no stream is open. */
    fun outputInfo(): OutputInfo?

    /** Fixed rate for the next open; 0 follows each source. See `NativeEngine.setOutputRate`. */
    fun setOutputRate(rate: Int): Int

    /** The rates a stream on [deviceId] would get; null when the probe fails. */
    fun probeOutput(deviceId: Int): ProbedOutput?

    /** [listener] runs on a native thread and must only post work. Null removes it. */
    fun listenForWake(listener: (() -> Unit)?) {}

    /** Destroys the engine. No other call is allowed afterwards. */
    fun release()
}

data class OutputInfo(
    val sampleRate: Int,
    val channels: Int,
    val format: Int,
    val hwSampleRate: Int,
    val hwChannels: Int,
    val hwFormat: Int,
    val deviceId: Int,
)

/** Raw AAudio values of a probe stream; either may be out of the range `setOutputRate` accepts. */
data class ProbedOutput(val sampleRate: Int, val hwSampleRate: Int)

/** The rates `EngineApi.setOutputRate` accepts. */
val OUTPUT_RATE_RANGE = 8_000..768_000

/**
 * The rate an Auto engine-resample plan opens at on the route a probe reached: the hardware
 * rate, the stream rate when the hardware rate is unusable, 0 (follow the source) when the
 * probe failed or both are out of [OUTPUT_RATE_RANGE].
 */
fun autoOutputRate(probed: ProbedOutput?): Int = when {
    probed == null -> 0
    probed.hwSampleRate in OUTPUT_RATE_RANGE -> probed.hwSampleRate
    probed.sampleRate in OUTPUT_RATE_RANGE -> probed.sampleRate
    else -> 0
}

/** The ordinal equals the upstream `State::as_u8`. */
enum class EngineState { IDLE, PLAYING, PAUSED, STALLED }

enum class EventKind(val code: Int) {
    STATE_CHANGED(1),
    TRACK_STARTED(2),
    TRACK_ENDED(3),
    QUEUE_EMPTY(4),
    DEVICE_CHANGED(5),
    DEVICE_LOST(6),
    ERROR(7),
}

data class EnginePosition(
    val state: EngineState,
    val token: Long,
    val frame: Long,
    val totalFrames: Long,
    val sampleRate: Int,
)

data class EngineEvent(val kind: EventKind, val token: Long, val code: Int, val timeNs: Long)

/** [EngineApi] over [NativeEngine]. Like every [EngineApi], it is used from one thread only. */
internal class NativeEngineApi : EngineApi {
    private var handle = NativeEngine.create()
    private var installedWake: (() -> Unit)? = null
    private val positionOut = LongArray(POSITION_LEN)
    private val eventsOut = LongArray(EVENT_BATCH * EVENT_LEN)
    private val outputInfoOut = IntArray(OUTPUT_INFO_LEN)
    private val probeOut = IntArray(PROBE_LEN)

    init {
        check(handle != 0L) { "native engine creation failed" }
    }

    override fun openDevice() = NativeEngine.openDevice(handle)

    override fun closeDevice(playOutTail: Boolean) = NativeEngine.closeDevice(handle, playOutTail)

    override fun load(slot: Int, path: String, startFrame: Long, token: Long, playOutTail: Boolean) =
        NativeEngine.load(handle, slot, path, startFrame, token, playOutTail)

    override fun clear(slot: Int) = NativeEngine.clear(handle, slot)
    override fun play() = NativeEngine.play(handle)
    override fun pause() = NativeEngine.pause(handle)
    override fun stop() = NativeEngine.stop(handle)
    override fun seek(frame: Long) = NativeEngine.seek(handle, frame)
    override fun skipToNext() = NativeEngine.skipToNext(handle)
    override fun setVolume(gain: Float) = NativeEngine.setVolume(handle, gain)
    override fun setOutput(format: Int, deviceId: Int) = NativeEngine.setOutput(handle, format, deviceId)

    override fun position(): EnginePosition {
        NativeEngine.position(handle, positionOut)
        return EnginePosition(
            state = EngineState.entries.getOrElse(positionOut[0].toInt()) { EngineState.IDLE },
            token = positionOut[1],
            frame = positionOut[2],
            totalFrames = positionOut[3],
            sampleRate = positionOut[4].toInt(),
        )
    }

    override fun pollEvents(): List<EngineEvent> {
        val events = ArrayList<EngineEvent>()
        // A full batch means more may be waiting.
        do {
            val count = NativeEngine.pollEvents(handle, eventsOut)
            for (i in 0 until count) {
                val base = i * EVENT_LEN
                // A kind this build does not know is skipped: events are only hints.
                val kind = EventKind.entries.firstOrNull { it.code.toLong() == eventsOut[base] } ?: continue
                events += EngineEvent(
                    kind = kind,
                    token = eventsOut[base + 1],
                    code = eventsOut[base + 2].toInt(),
                    timeNs = eventsOut[base + 3],
                )
            }
        } while (count == EVENT_BATCH)
        return events
    }

    override fun outputInfo(): OutputInfo? {
        NativeEngine.outputInfo(handle, outputInfoOut)
        val o = outputInfoOut
        if (o[OUTPUT_INFO_OPEN] == 0) return null
        return OutputInfo(o[0], o[1], o[2], o[3], o[4], o[5], o[6])
    }

    override fun setOutputRate(rate: Int) = NativeEngine.setOutputRate(handle, rate)

    override fun probeOutput(deviceId: Int): ProbedOutput? {
        if (NativeEngine.probeOutput(deviceId, probeOut) != 0) return null
        return ProbedOutput(probeOut[0], probeOut[1])
    }

    override fun listenForWake(listener: (() -> Unit)?) {
        clearWakeListener()
        installedWake = listener
        if (listener != null) NativeEngine.wakeListener = listener
    }

    /** The listener is global; an older instance must not remove a newer instance's. */
    private fun clearWakeListener() {
        if (NativeEngine.wakeListener === installedWake) NativeEngine.wakeListener = null
        installedWake = null
    }

    override fun release() {
        clearWakeListener()
        // Destroy once; a stale handle must not reach native code.
        val h = handle
        handle = 0
        NativeEngine.destroy(h)
    }

    private companion object {
        const val POSITION_LEN = 5
        const val OUTPUT_INFO_LEN = 8
        const val OUTPUT_INFO_OPEN = 7
        const val PROBE_LEN = 2
        const val EVENT_LEN = 4
        const val EVENT_BATCH = 32
    }
}
