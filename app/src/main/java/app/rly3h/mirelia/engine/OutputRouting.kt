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

/**
 * What the output is configured with: the stream [format], the target device and the preferred mixer attributes, if any.
 *
 * [engineResample]: open at a fixed rate and let the engine resample tracks at other rates.
 * [fixedRate] is that rate; 0 with [engineResample] means the route's probed rate, and it is
 * always 0 without [engineResample]. A USB resample plan (mixer = the target entry, [fixedRate] =
 * its rate) is built by `OutputSelection.plan`; `DEFAULT` with "Resample in app" on (fixedRate =
 * the "Output rate" setting) by `OutputRouteController.planFor`.
 */
data class OutputPlan(
    val format: PcmFormat,
    val deviceId: Int,
    val mixer: MixerEntry?,
    val engineResample: Boolean = false,
    val fixedRate: Int = 0,
) {
    companion object {
        val DEFAULT = OutputPlan(PcmFormat.FLOAT, 0, null)
    }
}

/** The output settings the route controller plans with; 0 is Auto everywhere. */
data class OutputPrefs(
    val usbRate: Int = 0,
    val usbBits: Int = 0,
    val resampleOther: Boolean = false,
    val otherRate: Int = 0,
)

enum class OutputPath { NONE, BIT_PERFECT, NATIVE_RATE, RESAMPLED }

/** [sourceRate] is the current track's rate, 0 when unknown. */
data class OutputStatus(
    val path: OutputPath,
    val plan: OutputPlan?,
    val info: OutputInfo?,
    val sourceRate: Int = 0,
) {
    companion object {
        val NONE = OutputStatus(OutputPath.NONE, null, null)
    }
}

/**
 * Classifies the output from the applied [plan], the stream read-back [info] and the current
 * track's [sourceRate].
 *
 * Bit-perfect needs a plan whose mixer entry is bit-perfect, a read-back where the stream
 * format is the plan format and the hardware format, rate and channels equal the stream's, and
 * a source rate equal to the stream rate. A matching read-back is necessary but not sufficient
 * for real bit-perfect output.
 *
 * A source rate of 0 counts as the stream rate, because without engine resampling the stream
 * follows the source. The exception is bit-perfect on a plan with `engineResample`: there 0
 * means "not known yet", so the path stays `NATIVE_RATE` until the rate is known. The source
 * rate makes the result per track: on a resample plan, a track at the entry rate plays
 * unchanged, any other track is resampled by the engine.
 */
fun classify(plan: OutputPlan?, info: OutputInfo?, sourceRate: Int = 0): OutputPath {
    if (info == null) return OutputPath.NONE
    if (info.hwSampleRate != info.sampleRate) return OutputPath.RESAMPLED
    if (sourceRate != 0 && sourceRate != info.sampleRate) return OutputPath.RESAMPLED
    val sourceKnown = sourceRate != 0 || plan?.engineResample != true
    val bitPerfect = sourceKnown &&
        plan?.mixer?.bitPerfect == true &&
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
     * `applied.mixer == null` (the engine itself rejects rate/channel changes with -2). On a USB
     * resample plan, a track fits when it plays on the applied entry: resampled by the engine,
     * or as its own exact entry.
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
