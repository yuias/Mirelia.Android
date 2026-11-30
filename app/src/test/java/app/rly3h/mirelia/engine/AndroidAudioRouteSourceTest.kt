package app.rly3h.mirelia.engine

import android.media.AudioFormat
import android.media.AudioMixerAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The platform object mapping only; the route queries need a device. */
@RunWith(RobolectricTestRunner::class)
class AndroidAudioRouteSourceTest {
    private fun attributes(encoding: Int, behavior: Int, mask: Int = AudioFormat.CHANNEL_OUT_STEREO) =
        AudioMixerAttributes.Builder(
            AudioFormat.Builder().setEncoding(encoding).setSampleRate(96_000).setChannelMask(mask).build(),
        ).setMixerBehavior(behavior).build()

    @Test
    fun entryOfMapsFormatMaskAndBehavior() {
        val bitPerfect = attributes(
            AudioFormat.ENCODING_PCM_24BIT_PACKED,
            AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,
        )
        val default = attributes(
            AudioFormat.ENCODING_PCM_16BIT,
            AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT,
            AudioFormat.CHANNEL_OUT_MONO,
        )

        assertEquals(
            MixerEntry(96_000, 2, AudioFormat.CHANNEL_OUT_STEREO, PcmFormat.I24_PACKED, bitPerfect = true),
            AndroidAudioRouteSource.entryOf(bitPerfect),
        )
        assertEquals(
            MixerEntry(96_000, 1, AudioFormat.CHANNEL_OUT_MONO, PcmFormat.I16, bitPerfect = false),
            AndroidAudioRouteSource.entryOf(default),
        )
    }

    @Test
    fun entryOfDropsFloatAndUnknownEncodings() {
        val behavior = AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT

        assertNull(AndroidAudioRouteSource.entryOf(attributes(AudioFormat.ENCODING_PCM_FLOAT, behavior)))
        assertNull(AndroidAudioRouteSource.entryOf(attributes(AudioFormat.ENCODING_PCM_8BIT, behavior)))
    }

    @Test
    fun rebuiltAttributesRoundTrip() {
        for (format in listOf(PcmFormat.I16, PcmFormat.I24_PACKED, PcmFormat.I32)) {
            for (bitPerfect in listOf(true, false)) {
                val entry = MixerEntry(192_000, 2, AudioFormat.CHANNEL_OUT_STEREO, format, bitPerfect)
                val rebuilt = AndroidAudioRouteSource.mixerAttributesOf(entry)

                assertEquals(entry, AndroidAudioRouteSource.entryOf(rebuilt))
            }
        }
    }

    @Test
    fun entryOfDropsIndexMaskOnlyFormats() {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(96_000)
            .setChannelIndexMask(0x3)
            .build()
        val attributes = AudioMixerAttributes.Builder(format)
            .setMixerBehavior(AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT)
            .build()

        assertNull(AndroidAudioRouteSource.entryOf(attributes))
    }
}
