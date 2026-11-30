package app.rly3h.mirelia.engine

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Drives the native engine against the device's real AAudio stack. */
@RunWith(AndroidJUnit4::class)
class NativeOutputTest {
    private lateinit var wav: File

    @Before
    fun writeWav() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        wav = File(context.cacheDir, "native-output-test.wav")
        val frames = SAMPLE_RATE
        val dataSize = frames * CHANNELS * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(CHANNELS.toShort())
        buf.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * CHANNELS * 2)
        buf.putShort((CHANNELS * 2).toShort()).putShort(16)
        buf.put("data".toByteArray()).putInt(dataSize)
        for (i in 0 until frames) {
            val v = (sin(2.0 * PI * 440.0 * i / SAMPLE_RATE) * 0.5 * Short.MAX_VALUE).toInt().toShort()
            repeat(CHANNELS) { buf.putShort(v) }
        }
        wav.writeBytes(buf.array())
    }

    @After
    fun deleteWav() {
        wav.delete()
    }

    @Test
    fun libraryLoadsAndEngineCreates() {
        Log.i(TAG, "page size = ${Os.sysconf(OsConstants._SC_PAGESIZE)}")
        val handle = NativeEngine.create()
        assertNotEquals(0L, handle)
        NativeEngine.destroy(handle)
    }

    @Test
    fun opensFloatStream() = opensStream(AAUDIO_FORMAT_FLOAT)

    @Test
    fun opensI16Stream() = opensStream(AAUDIO_FORMAT_PCM_I16)

    @Test
    fun opensI24PackedStream() = opensStream(AAUDIO_FORMAT_PCM_I24_PACKED)

    @Test
    fun opensI32Stream() = opensStream(AAUDIO_FORMAT_PCM_I32)

    @Test
    fun nonUsbOutputsReportNoMixerAttributes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = context.getSystemService(AudioManager::class.java)
        for (device in audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            val attributes = audioManager.getSupportedMixerAttributes(device)
            if (device.type in USB_TYPES) {
                Log.i(TAG, "usb output ${device.id} type=${device.type} mixerAttributes=${attributes.size}")
            } else {
                assertTrue(
                    "device ${device.id} type=${device.type} reports ${attributes.size} mixer attributes",
                    attributes.isEmpty(),
                )
            }
        }
    }

    @Test
    fun cutDropReturnsQuickly() {
        val handle = startPlaying(AAUDIO_FORMAT_FLOAT)
        try {
            SystemClock.sleep(PLAY_MS)
            val startNs = SystemClock.elapsedRealtimeNanos()
            NativeEngine.closeDevice(handle, false)
            val ms = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000
            Log.i(TAG, "cut drop: closeDevice(playOutTail=false) took $ms ms")
            assertTrue("cut drop took $ms ms", ms < 150)
        } finally {
            NativeEngine.destroy(handle)
        }
    }

    @Test
    fun playOutDropWaitsForBufferedTail() {
        val handle = startPlaying(AAUDIO_FORMAT_FLOAT)
        try {
            SystemClock.sleep(PLAY_MS)
            val info = IntArray(OUTPUT_INFO_SIZE)
            NativeEngine.outputInfo(handle, info)
            val startNs = SystemClock.elapsedRealtimeNanos()
            NativeEngine.closeDevice(handle, true)
            val ms = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000
            Log.i(
                TAG,
                "play-out drop: closeDevice(playOutTail=true) took $ms ms, " +
                    "outputInfo before close = ${info.toList()}",
            )
            // The native wait is bounded by min(2 s, capacity / rate + 100 ms). The lower
            // bound catches a close that cuts the queued tail (observed tail: 45-91 ms).
            assertTrue("play-out drop took $ms ms", ms in 30..2_500)
        } finally {
            NativeEngine.destroy(handle)
        }
    }

    /** Creates an engine, opens [format] and starts the WAV; the caller destroys the handle. */
    private fun startPlaying(format: Int): Long {
        val handle = NativeEngine.create()
        assertNotEquals(0L, handle)
        try {
            assertEquals(0, NativeEngine.setOutput(handle, format, 0))
            assertEquals(0, NativeEngine.openDevice(handle))
            assertEquals(0, NativeEngine.load(handle, 0, wav.path, 0L, 1L, false))
            assertEquals(0, NativeEngine.play(handle))
        } catch (t: Throwable) {
            NativeEngine.destroy(handle)
            throw t
        }
        return handle
    }

    private fun opensStream(format: Int) {
        val handle = startPlaying(format)
        try {
            SystemClock.sleep(PLAY_MS)
            val position = LongArray(POSITION_SIZE)
            NativeEngine.position(handle, position)
            assertEquals(STATE_PLAYING, position[0])
            val info = IntArray(OUTPUT_INFO_SIZE)
            NativeEngine.outputInfo(handle, info)
            assertEquals("open", 1, info[7])
            assertEquals("rate", SAMPLE_RATE, info[0])
            assertEquals("channels", CHANNELS, info[1])
            assertEquals("format", format, info[2])
            assertTrue("hwRate ${info[3]}", info[3] > 0)
            assertTrue("hwChannels ${info[4]}", info[4] > 0)
            assertTrue("hwFormat ${info[5]}", info[5] > 0)
            Log.i(
                TAG,
                "requested format=$format rate=${info[0]} channels=${info[1]} format=${info[2]} " +
                    "hwRate=${info[3]} hwChannels=${info[4]} hwFormat=${info[5]} " +
                    "deviceId=${info[6]} open=${info[7]}",
            )
            NativeEngine.stop(handle)
            NativeEngine.closeDevice(handle, false)
        } finally {
            NativeEngine.destroy(handle)
        }
    }

    private companion object {
        const val TAG = "MireliaOutputTest"
        const val SAMPLE_RATE = 44_100
        const val CHANNELS = 2
        const val PLAY_MS = 300L
        const val STATE_PLAYING = 1L
        const val POSITION_SIZE = 5
        const val OUTPUT_INFO_SIZE = 8

        const val AAUDIO_FORMAT_PCM_I16 = 1
        const val AAUDIO_FORMAT_FLOAT = 2
        const val AAUDIO_FORMAT_PCM_I24_PACKED = 3
        const val AAUDIO_FORMAT_PCM_I32 = 4

        val USB_TYPES = setOf(
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}
