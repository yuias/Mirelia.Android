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

    @Test
    fun otherAutoRateFollowsTheProbeAndTheRoute() = runTest {
        val source = FakeSource()
        var probed: ProbedOutput? = ProbedOutput(48_000, 48_000)
        val probes = mutableListOf<Int>()
        val emitted = mutableListOf<Int>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            otherAutoRateFlow(source, { probes += it; probed }, UnconfinedTestDispatcher(testScheduler)).toList(emitted)
        }

        // The hardware rate wins; the stream rate is used when the hardware rate is unusable.
        probed = ProbedOutput(48_000, 96_000)
        source.listener!!.invoke()
        probed = ProbedOutput(44_100, 0)
        source.listener!!.invoke()
        probed = null
        source.listener!!.invoke()
        // A routed USB DAC has its own settings, so Auto of the other outputs is not shown.
        probed = ProbedOutput(48_000, 48_000)
        source.device = 7
        source.listener!!.invoke()

        assertEquals(listOf(48_000, 96_000, 44_100, 0, 0), emitted)
        assertEquals(listOf(0, 0, 0, 0), probes)
        job.cancel()
        job.join()
        assertNull(source.listener)
    }
}
