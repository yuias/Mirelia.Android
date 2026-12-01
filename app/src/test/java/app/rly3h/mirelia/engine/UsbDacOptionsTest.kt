package app.rly3h.mirelia.engine

import android.media.AudioFormat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UsbDacOptionsTest {
    private val stereo = AudioFormat.CHANNEL_OUT_STEREO
    private val mono = AudioFormat.CHANNEL_OUT_MONO

    private fun entry(rate: Int, format: PcmFormat, bitPerfect: Boolean, channels: Int = 2) =
        MixerEntry(rate, channels, if (channels == 1) mono else stereo, format, bitPerfect)

    private val entries = listOf(
        entry(96_000, PcmFormat.I24_PACKED, bitPerfect = true),
        entry(44_100, PcmFormat.I16, bitPerfect = false),
        entry(48_000, PcmFormat.I24_PACKED, bitPerfect = true, channels = 1),
        entry(1_536_000, PcmFormat.I32, bitPerfect = true),
    )

    private class FakeSource : AudioRouteSource {
        var device: Int? = null
        var entries: List<MixerEntry> = emptyList()
        var listener: (() -> Unit)? = null

        override fun usbMediaDeviceId() = device
        override fun mixerEntries(deviceId: Int) = if (deviceId == device) entries else emptyList()
        override fun setPreferred(deviceId: Int, entry: MixerEntry) = true
        override fun clearPreferred(deviceId: Int) = true
        override fun setRouteListener(onChange: (() -> Unit)?) {
            listener = onChange
        }
    }

    @Test
    fun optionsAreDistinctAscendingOverAllEntries() {
        assertEquals(UsbDacOptions(listOf(44_100, 48_000, 96_000), listOf(16, 24)), usbDacOptionsOf(entries))
        assertNull(usbDacOptionsOf(emptyList()))
        assertNull(usbDacOptionsOf(listOf(entries.last())))
    }

    @Test
    fun flowEmitsOnStartAndOnRouteChange() = runTest {
        val source = FakeSource()
        val emitted = mutableListOf<UsbDacOptions?>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            usbDacOptionsFlow(source, UnconfinedTestDispatcher(testScheduler)).toList(emitted)
        }

        assertEquals(listOf<UsbDacOptions?>(null), emitted)
        assertNotNull(source.listener)

        source.device = 7
        source.entries = entries
        source.listener!!.invoke()

        assertEquals(listOf(null, usbDacOptionsOf(entries)), emitted)

        job.cancel()
        job.join()
        assertNull(source.listener)
    }

    @Test
    fun deviceWithoutIntegerEntriesGivesNull() = runTest {
        val source = FakeSource().apply { device = 7 }
        val emitted = mutableListOf<UsbDacOptions?>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            usbDacOptionsFlow(source, UnconfinedTestDispatcher(testScheduler)).toList(emitted)
        }

        assertEquals(listOf<UsbDacOptions?>(null), emitted)
        job.cancel()
    }
}
