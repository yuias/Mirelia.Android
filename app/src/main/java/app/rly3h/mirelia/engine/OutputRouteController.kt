package app.rly3h.mirelia.engine

import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Handler
import android.os.Looper
import app.rly3h.mirelia.library.NativeTags
import app.rly3h.mirelia.library.TagResult

/** Every Android call the route controller makes, so the selection logic runs on the JVM. */
interface AudioRouteSource {
    /** Id of the device media currently routes to, if it is a USB device, headset or accessory. */
    fun usbMediaDeviceId(): Int?

    /** The device's supported mixer attributes as [MixerEntry]; empty for an unknown id. */
    fun mixerEntries(deviceId: Int): List<MixerEntry>

    /** Sets [entry] as the preferred mixer attributes for media on the device; false if refused. */
    fun setPreferred(deviceId: Int, entry: MixerEntry): Boolean

    /** Clears the preferred mixer attributes for media on the device; false if the device is gone. */
    fun clearPreferred(deviceId: Int): Boolean

    /** Calls [onChange] when an output device is added or removed; null removes the listener. */
    fun setRouteListener(onChange: (() -> Unit)?)
}

/** The format of a track from its tags, or null when it cannot be read. */
fun interface TrackFormatSource {
    fun formatOf(path: String): TrackFormat?

    companion object {
        /** Reads the stream properties with lofty through [NativeTags]. */
        val Native = TrackFormatSource { path -> NativeTags.read(path, null)?.toTrackFormat() }
    }
}

/** Null when the sample rate or the channel count is unknown (0). */
internal fun TagResult.toTrackFormat(): TrackFormat? {
    if (sampleRate <= 0 || channels <= 0) return null
    return TrackFormat(sampleRate, channels, bitDepth?.takeIf { it > 0 })
}

/**
 * Plans the output for USB devices: a bit-perfect or native-rate mixer entry when the track
 * matches one, an engine-resampling plan into a listed entry when it does not, FLOAT when no
 * entry can take it. On other routes it plans an engine-resampling [OutputPlan.DEFAULT] when the
 * output settings ask for it. Every call comes from the engine thread, which owns [remembered].
 *
 * [prefs] is read once per [planFor] and [fits] call, so the rate and bit depth of one decision
 * come from the same snapshot; it may be called from the engine thread while another thread
 * updates the settings.
 */
class OutputRouteController(
    private val source: AudioRouteSource,
    private val formats: TrackFormatSource,
    private val prefs: () -> OutputPrefs = { OutputPrefs() },
) : OutputRouting {
    /** The device this controller set preferred mixer attributes on, until it clears them. */
    private var remembered: Int? = null

    override fun planFor(path: String): OutputPlan {
        val p = prefs()
        val usb = source.usbMediaDeviceId()
        if (usb == null) {
            return if (p.resampleOther) {
                OutputPlan.DEFAULT.copy(engineResample = true, fixedRate = p.otherRate)
            } else {
                OutputPlan.DEFAULT
            }
        }
        return OutputSelection.plan(usb, source.mixerEntries(usb), formats.formatOf(path), p.usbRate, p.usbBits)
    }

    override fun fits(applied: OutputPlan, path: String): Boolean {
        val p = prefs()
        return OutputSelection.fits(
            applied,
            source.mixerEntries(applied.deviceId),
            formats.formatOf(path),
            p.usbRate,
            p.usbBits,
        )
    }

    override fun apply(plan: OutputPlan): Boolean {
        val mixer = plan.mixer
        if (mixer == null) {
            clear()
            return true
        }
        if (remembered != plan.deviceId) clear()
        if (!source.setPreferred(plan.deviceId, mixer)) return false
        remembered = plan.deviceId
        return true
    }

    override fun clear() {
        val device = remembered ?: return
        remembered = null
        source.clearPreferred(device)
    }
}

class AndroidAudioRouteSource(
    private val audioManager: AudioManager,
    private val mainLooper: Looper = Looper.getMainLooper(),
) : AudioRouteSource {
    private var callback: AudioDeviceCallback? = null

    override fun usbMediaDeviceId(): Int? {
        val device = audioManager.getAudioDevicesForAttributes(MEDIA).firstOrNull() ?: return null
        return device.id.takeIf { device.type in USB_TYPES }
    }

    override fun mixerEntries(deviceId: Int): List<MixerEntry> {
        val device = outputDevice(deviceId) ?: return emptyList()
        return audioManager.getSupportedMixerAttributes(device).mapNotNull(::entryOf)
    }

    override fun setPreferred(deviceId: Int, entry: MixerEntry): Boolean {
        val device = outputDevice(deviceId) ?: return false
        return audioManager.setPreferredMixerAttributes(MEDIA, device, mixerAttributesOf(entry))
    }

    override fun clearPreferred(deviceId: Int): Boolean {
        val device = outputDevice(deviceId) ?: return false
        return audioManager.clearPreferredMixerAttributes(MEDIA, device)
    }

    override fun setRouteListener(onChange: (() -> Unit)?) {
        callback?.let(audioManager::unregisterAudioDeviceCallback)
        callback = onChange?.let { notify ->
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    if (addedDevices.any { it.isSink }) notify()
                }
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    if (removedDevices.any { it.isSink }) notify()
                }
            }.also { audioManager.registerAudioDeviceCallback(it, Handler(mainLooper)) }
        }
    }

    private fun outputDevice(deviceId: Int): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == deviceId }

    internal companion object {
        // Preferred mixer attributes apply to USAGE_MEDIA only.
        val MEDIA: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val USB_TYPES = setOf(
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
        )

        /**
         * Null for an encoding [OutputSelection.pcmFormatOf] rejects and for a format without
         * an output channel mask, which could not be rebuilt for [mixerAttributesOf].
         */
        fun entryOf(attributes: AudioMixerAttributes): MixerEntry? {
            val format = attributes.format
            val pcm = OutputSelection.pcmFormatOf(format.encoding) ?: return null
            if (format.channelMask == 0) return null
            return MixerEntry(
                sampleRate = format.sampleRate,
                channels = format.channelCount,
                channelMask = format.channelMask,
                format = pcm,
                bitPerfect = attributes.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,
            )
        }

        /** Rebuilds the platform object with the entry's exact channel mask. */
        fun mixerAttributesOf(entry: MixerEntry): AudioMixerAttributes {
            val format = AudioFormat.Builder()
                .setEncoding(encodingOf(entry.format))
                .setSampleRate(entry.sampleRate)
                .setChannelMask(entry.channelMask)
                .build()
            return AudioMixerAttributes.Builder(format)
                .setMixerBehavior(
                    if (entry.bitPerfect) {
                        AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                    } else {
                        AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT
                    },
                )
                .build()
        }

        private fun encodingOf(format: PcmFormat): Int = when (format) {
            PcmFormat.I16 -> AudioFormat.ENCODING_PCM_16BIT
            PcmFormat.I24_PACKED -> AudioFormat.ENCODING_PCM_24BIT_PACKED
            PcmFormat.I32 -> AudioFormat.ENCODING_PCM_32BIT
            PcmFormat.FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
        }
    }
}
