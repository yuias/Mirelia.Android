package app.rly3h.mirelia.engine

import android.media.AudioFormat

/** Picks the output for a track from what a USB device lists. Pure: no platform calls besides constants. */
object OutputSelection {
    /**
     * Integer entries with the track's exact rate and channel count; bit-perfect entries
     * before default ones; within a tier the format whose bits equal the track's bit depth,
     * else the deepest. Null if none. A mono track with no mono entry gets null (no upmix).
     */
    fun choose(entries: List<MixerEntry>, track: TrackFormat): MixerEntry? {
        val matching = entries.filter {
            it.format != PcmFormat.FLOAT && it.sampleRate == track.sampleRate && it.channels == track.channels
        }
        val tier = matching.filter { it.bitPerfect }.ifEmpty { matching }
        return tier.firstOrNull { it.format.bits == track.bitDepth } ?: tier.maxByOrNull { it.format.bits }
    }

    /**
     * The rates `setOutputRate` accepts (above 768000 it returns -1) and the settings store
     * keeps for the USB output rate.
     */
    val USB_RATE_RANGE: IntRange = 8_000..768_000

    /**
     * The entry to resample [track] into when [choose] finds no exact match; call it only then,
     * so the result's rate differs from the track's. Null when no integer entry in
     * [USB_RATE_RANGE] has the track's channel count.
     *
     * Candidates are those entries. The rate is [usbRate] when a candidate has it; otherwise
     * Auto over the bit-perfect candidates (all of them when none is bit-perfect): the smallest
     * rate at or above the track's in the track's rate family, else the smallest at or above,
     * else the highest. At that rate the entry is the one with [usbBits] when listed there,
     * else the bit-perfect tier first, then the deepest. An explicit rate and an explicit bit
     * depth fall back to Auto independently; neither overrides an exact match.
     */
    fun target(entries: List<MixerEntry>, track: TrackFormat, usbRate: Int = 0, usbBits: Int = 0): MixerEntry? {
        val candidates = entries.filter {
            it.format != PcmFormat.FLOAT && it.channels == track.channels && it.sampleRate in USB_RATE_RANGE
        }
        if (candidates.isEmpty()) return null

        val rate = if (usbRate > 0 && candidates.any { it.sampleRate == usbRate }) {
            usbRate
        } else {
            val tier = candidates.filter { it.bitPerfect }.ifEmpty { candidates }
            val rates = tier.map { it.sampleRate }.distinct().sorted()
            val source = track.sampleRate
            val family = familyOf(source)
            val atOrAbove = rates.filter { it >= source }
            (family?.let { f -> atOrAbove.firstOrNull { familyOf(it) == f } } ?: atOrAbove.firstOrNull() ?: rates.last())
        }

        val atRate = candidates.filter { it.sampleRate == rate }
        val sized = if (usbBits > 0) atRate.filter { it.format.bits == usbBits }.ifEmpty { atRate } else atRate
        val tier = sized.filter { it.bitPerfect }.ifEmpty { sized }
        return tier.maxByOrNull { it.format.bits }
    }

    /**
     * The 44.1 kHz family is the multiples of 11025, the 48 kHz family the multiples of 8000;
     * no rate up to 768 kHz is in both. A rate in neither has no family.
     */
    private fun familyOf(rate: Int): Int? = when {
        rate % 11_025 == 0 -> 44_100
        rate % 8_000 == 0 -> 48_000
        else -> null
    }

    /**
     * No USB device: [OutputPlan.DEFAULT]. An unknown [track]: FLOAT on the USB device with no
     * mixer. A track with an exact match plays on that entry as it is (passthrough; the
     * settings are ignored). Otherwise the engine resamples into the [target] entry at its
     * rate, and with no target the plan is FLOAT without a mixer.
     */
    fun plan(
        usbDeviceId: Int?,
        entries: List<MixerEntry>,
        track: TrackFormat?,
        usbRate: Int = 0,
        usbBits: Int = 0,
    ): OutputPlan {
        if (usbDeviceId == null) return OutputPlan.DEFAULT
        if (track == null) return OutputPlan(PcmFormat.FLOAT, usbDeviceId, null)
        choose(entries, track)?.let { return OutputPlan(it.format, usbDeviceId, it) }
        val target = target(entries, track, usbRate, usbBits) ?: return OutputPlan(PcmFormat.FLOAT, usbDeviceId, null)
        return OutputPlan(target.format, usbDeviceId, target, engineResample = true, fixedRate = target.sampleRate)
    }

    /**
     * Whether [track] plays on [applied] without a reopen. True when `applied.mixer == null`;
     * false when the track is unknown.
     *
     * On an engine-resample plan the track fits when the entry it would play on is the applied
     * one: its own exact match if it has one, else its [target]. A track whose own entry is the
     * applied one is not resampled (the stream is already at that rate), so it plays untouched.
     *
     * On a passthrough plan the track's exact match must be in the same tier as the applied
     * entry, with the same rate and channels and no more bits than the applied stream. A track
     * without an exact match never fits there: that stream follows the source rate, so the
     * engine could not resample into it.
     */
    fun fits(
        applied: OutputPlan,
        entries: List<MixerEntry>,
        track: TrackFormat?,
        usbRate: Int = 0,
        usbBits: Int = 0,
    ): Boolean {
        val mixer = applied.mixer ?: return true
        if (track == null) return false
        if (applied.engineResample) return (choose(entries, track) ?: target(entries, track, usbRate, usbBits)) == mixer
        val chosen = choose(entries, track) ?: return false
        return chosen.bitPerfect == mixer.bitPerfect &&
            chosen.sampleRate == mixer.sampleRate &&
            chosen.channels == mixer.channels &&
            chosen.format.bits <= applied.format.bits
    }

    /**
     * `ENCODING_PCM_16BIT` to I16, `_24BIT_PACKED` to I24_PACKED, `_32BIT` to I32; everything
     * else is null, FLOAT included because it never matches a USB mixer entry.
     */
    fun pcmFormatOf(encoding: Int): PcmFormat? = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> PcmFormat.I16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> PcmFormat.I24_PACKED
        AudioFormat.ENCODING_PCM_32BIT -> PcmFormat.I32
        else -> null
    }
}
