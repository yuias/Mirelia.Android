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
     * No USB device: [OutputPlan.DEFAULT]. An unknown [track] or no choice: FLOAT on the USB
     * device with no mixer. Otherwise the chosen entry's format and the entry itself.
     */
    fun plan(usbDeviceId: Int?, entries: List<MixerEntry>, track: TrackFormat?): OutputPlan {
        if (usbDeviceId == null) return OutputPlan.DEFAULT
        val entry = track?.let { choose(entries, it) } ?: return OutputPlan(PcmFormat.FLOAT, usbDeviceId, null)
        return OutputPlan(entry.format, usbDeviceId, entry)
    }

    /**
     * Whether [track] plays on [applied] without a reopen. True when `applied.mixer == null`.
     * Otherwise the track must be known and its choice must be in the same tier as the
     * applied entry, with the same rate and channels and no more bits than the applied stream.
     */
    fun fits(applied: OutputPlan, entries: List<MixerEntry>, track: TrackFormat?): Boolean {
        val mixer = applied.mixer ?: return true
        val chosen = track?.let { choose(entries, it) } ?: return false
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
