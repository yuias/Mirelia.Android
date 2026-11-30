package app.rly3h.mirelia.engine

/** [aaudio] is the AAudio format code that `EngineApi.setOutput` takes. */
enum class PcmFormat(val aaudio: Int, val bits: Int) { I16(1, 16), FLOAT(2, 32), I24_PACKED(3, 24), I32(4, 32) }

/** [bitDepth] null: lossy or float source (wants the deepest format). */
data class TrackFormat(val sampleRate: Int, val channels: Int, val bitDepth: Int?)

data class MixerEntry(
    val sampleRate: Int,
    val channels: Int,
    val channelMask: Int,
    val format: PcmFormat,
    val bitPerfect: Boolean,
)

/** What the output is configured with: the stream [format], the target device and the preferred mixer attributes, if any. */
data class OutputPlan(val format: PcmFormat, val deviceId: Int, val mixer: MixerEntry?) {
    companion object {
        val DEFAULT = OutputPlan(PcmFormat.FLOAT, 0, null)
    }
}

enum class OutputPath { NONE, BIT_PERFECT, NATIVE_RATE, RESAMPLED }

data class OutputStatus(val path: OutputPath, val plan: OutputPlan?, val info: OutputInfo?) {
    companion object {
        val NONE = OutputStatus(OutputPath.NONE, null, null)
    }
}

/**
 * Classifies the output from the applied [plan] and the stream read-back [info].
 *
 * Bit-perfect needs a plan whose mixer entry is bit-perfect and a read-back where the stream
 * format is the plan format and the hardware format, rate and channels equal the stream's.
 * A matching read-back is necessary but not sufficient for real bit-perfect output.
 */
fun classify(plan: OutputPlan?, info: OutputInfo?): OutputPath {
    if (info == null) return OutputPath.NONE
    if (info.hwSampleRate != info.sampleRate) return OutputPath.RESAMPLED
    val bitPerfect = plan?.mixer?.bitPerfect == true &&
        info.format == plan.format.aaudio &&
        info.hwFormat == info.format &&
        info.hwChannels == info.channels
    return if (bitPerfect) OutputPath.BIT_PERFECT else OutputPath.NATIVE_RATE
}

interface OutputRouting { // every call on the engine thread
    /** The plan a load(Current) of [path] needs now. Reads the route; changes nothing. */
    fun planFor(path: String): OutputPlan

    /**
     * Whether [path] can play on the [applied] plan without a reopen. Always true when
     * `applied.mixer == null` (the engine itself rejects rate/channel changes with -2).
     */
    fun fits(applied: OutputPlan, path: String): Boolean

    /**
     * Device closed. `plan.mixer != null`: set it as preferred mixer attributes for
     * `plan.deviceId`; false if the platform refused. `plan.mixer == null`: clear what this
     * routing set before; true.
     */
    fun apply(plan: OutputPlan): Boolean

    /** Device closed. Clears any preferred mixer attributes this routing set. */
    fun clear()

    /** Plans FLOAT on the OS route and sets nothing. */
    object Default : OutputRouting {
        override fun planFor(path: String): OutputPlan = OutputPlan.DEFAULT
        override fun fits(applied: OutputPlan, path: String): Boolean = true
        override fun apply(plan: OutputPlan): Boolean = true
        override fun clear() {}
    }
}
