package app.rly3h.mirelia.engine

import android.content.Context
import android.media.AudioManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the engine's own resampling (a fixed output rate, other-rate tracks converted to it)
 * against the device's real AAudio stack. Every test talks to `NativeEngine` on device 0, so
 * none depends on an app setting.
 */
@RunWith(AndroidJUnit4::class)
class NativeResampleTest {
    private val files = mutableListOf<File>()
    private var handle = 0L

    @After
    fun destroyEngine() {
        if (handle != 0L) NativeEngine.destroy(handle)
        handle = 0L
        files.forEach { it.delete() }
    }

    private fun sineWav(name: String, rate: Int, seconds: Int): File {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val frames = rate * seconds
        val dataSize = frames * CHANNELS * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(CHANNELS.toShort())
        buf.putInt(rate).putInt(rate * CHANNELS * 2)
        buf.putShort((CHANNELS * 2).toShort()).putShort(16)
        buf.put("data".toByteArray()).putInt(dataSize)
        for (i in 0 until frames) {
            val v = (sin(2.0 * PI * 440.0 * i / rate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
            repeat(CHANNELS) { buf.putShort(v) }
        }
        return File(context.cacheDir, name).also {
            it.writeBytes(buf.array())
            files += it
        }
    }

    /** A fresh engine with the device open; [rate] 0 follows each source. */
    private fun newEngine(format: Int, rate: Int): Long {
        if (handle != 0L) NativeEngine.destroy(handle)
        handle = NativeEngine.create()
        assertNotEquals(0L, handle)
        assertEquals(0, NativeEngine.setOutput(handle, format, 0))
        assertEquals(0, NativeEngine.setOutputRate(handle, rate))
        assertEquals(0, NativeEngine.openDevice(handle))
        return handle
    }

    /** The rate a `DEFAULT` plan would request: the probe's hardware rate, else its stream rate. */
    private fun probedRate(): Int {
        val out = IntArray(PROBE_SIZE)
        assertEquals(0, NativeEngine.probeOutput(0, out))
        val rate = listOf(out[1], out[0]).firstOrNull { it in MIN_RATE..MAX_RATE }
        assertTrue("probe gave no usable rate: ${out.toList()}", rate != null)
        return rate!!
    }

    private fun info(): List<Int> {
        val out = IntArray(INFO_SIZE)
        NativeEngine.outputInfo(handle, out)
        return out.toList()
    }

    private fun describeInfo(i: List<Int>) =
        "rate=${i[0]} channels=${i[1]} format=${i[2]} hwRate=${i[3]} hwChannels=${i[4]} " +
            "hwFormat=${i[5]} deviceId=${i[6]} open=${i[7]}"

    private class Sample(val atMs: Double, val state: Long, val token: Long, val frame: Long)

    private val positionOut = LongArray(POSITION_SIZE)

    private fun readSample(startNs: Long): Sample {
        NativeEngine.position(handle, positionOut)
        return Sample(
            (SystemClock.elapsedRealtimeNanos() - startNs) / 1e6,
            positionOut[0], positionOut[1], positionOut[2],
        )
    }

    /** Events as (kind, token, code) triples. */
    private fun drainEvents(into: MutableList<Triple<Long, Long, Long>>) {
        val out = LongArray(EVENTS_SIZE)
        val count = NativeEngine.pollEvents(handle, out)
        for (i in 0 until count) into += Triple(out[i * 4], out[i * 4 + 1], out[i * 4 + 2])
    }

    private fun describe(samples: List<Sample>): String {
        // Only the points where the state or the token changes, plus the first and last sample.
        val points = samples.filterIndexed { i, s ->
            i == 0 || i == samples.lastIndex ||
                s.state != samples[i - 1].state || s.token != samples[i - 1].token
        }
        return points.joinToString(" ") { "[%.0fms st=%d tok=%d fr=%d]".format(it.atMs, it.state, it.token, it.frame) }
    }

    private fun pluginFailures(events: List<Triple<Long, Long, Long>>) =
        events.filter { it.first == EVENT_ERROR && it.third == CODE_PLUGIN_FAILURE }

    /**
     * Plays a 1 s [currentRate] Current and loads a 1 s [nextRate] Next on an engine already open
     * at [format] and [outputRate]; asserts the advance never leaves Playing on one stream.
     */
    private fun assertNextAdvancesOnOneStream(currentRate: Int, nextRate: Int, tag: String) {
        val current = sineWav("resample-current-$currentRate.wav", currentRate, 1)
        val next = sineWav("resample-next-$nextRate.wav", nextRate, 1)
        assertEquals(0, NativeEngine.load(handle, SLOT_CURRENT, current.path, 0L, 1L, false))
        assertEquals(0, NativeEngine.play(handle))
        SystemClock.sleep(200)
        val before = info()
        val loadResult = NativeEngine.load(handle, SLOT_NEXT, next.path, 0L, 2L, false)
        Log.i(TAG, "$tag: load(Next) returned $loadResult, outputInfo before: ${describeInfo(before)}")
        assertEquals(0, loadResult)

        val startNs = SystemClock.elapsedRealtimeNanos()
        val samples = mutableListOf<Sample>()
        val events = mutableListOf<Triple<Long, Long, Long>>()
        var publishedAtMs = -1.0
        while (SystemClock.elapsedRealtimeNanos() - startNs < 4_000_000_000L) {
            val s = readSample(startNs)
            samples += s
            drainEvents(events)
            if (s.token == 2L && publishedAtMs < 0) publishedAtMs = s.atMs
            // Keep sampling a little after the advance to see that nothing leaves Playing.
            if (publishedAtMs >= 0 && s.atMs - publishedAtMs > 300) break
            SystemClock.sleep(10)
        }
        val after = info()
        drainEvents(events)
        Log.i(TAG, "$tag: outputInfo after: ${describeInfo(after)}")
        Log.i(TAG, "$tag: samples ${describe(samples)}")
        Log.i(TAG, "$tag: events (kind,token,code) = $events")

        assertTrue("token 2 never published: ${describe(samples)}", publishedAtMs >= 0)
        // Between play() and the first render the engine reports Stalled before token 1 is
        // published; the advance is what is under test, so the window starts at token 1.
        val notPlaying = samples.dropWhile { it.token != 1L }.filter { it.state != STATE_PLAYING }
        assertTrue("left Playing: ${describe(notPlaying)}", notPlaying.isEmpty())
        assertEquals("outputInfo changed across the advance", before, after)
        assertTrue("plugin failure: $events", pluginFailures(events).isEmpty())
    }

    @Test
    fun probeReportsRates() {
        val out = IntArray(PROBE_SIZE)
        val result = NativeEngine.probeOutput(0, out)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = context.getSystemService(AudioManager::class.java)
        Log.i(
            TAG,
            "probe result=$result streamRate=${out[0]} hwRate=${out[1]} " +
                "PROPERTY_OUTPUT_SAMPLE_RATE=${audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)}",
        )
        assertEquals(0, result)
        assertTrue("stream rate ${out[0]}", out[0] > 0)
    }

    @Test
    fun fixedRateStreamOpensAtProbedRate() {
        val rate = probedRate()
        newEngine(AAUDIO_FORMAT_FLOAT, rate)
        val wav = sineWav("resample-fixed-44k.wav", RATE_44K, 3)
        assertEquals(0, NativeEngine.load(handle, SLOT_CURRENT, wav.path, 0L, 1L, false))
        assertEquals(0, NativeEngine.play(handle))
        SystemClock.sleep(300)
        val opened = info()
        // The dumpsys read of this stream's track belongs to the emulator run, so mark the moment.
        Log.i(TAG, "fixed rate $rate: outputInfo ${describeInfo(opened)} FIXED_STREAM_PLAYING pid=${Process.myPid()}")
        assertEquals("stream rate", rate, opened[0])
        assertEquals("open", 1, opened[7])

        val events = mutableListOf<Triple<Long, Long, Long>>()
        val startNs = SystemClock.elapsedRealtimeNanos()
        while (SystemClock.elapsedRealtimeNanos() - startNs < 1_000_000_000L) {
            drainEvents(events)
            SystemClock.sleep(10)
        }
        drainEvents(events)
        Log.i(TAG, "fixed rate $rate: events (kind,token,code) = $events")
        assertTrue("plugin failure: $events", pluginFailures(events).isEmpty())
    }

    @Test
    fun otherRateNextAdvancesWithoutLeavingPlayingAtFixedRate() {
        val rate = probedRate()
        newEngine(AAUDIO_FORMAT_FLOAT, rate)
        assertNextAdvancesOnOneStream(RATE_44K, RATE_48K, "fixed $rate other-rate next")
    }

    @Test
    fun fixedRateIntegerStreamJoinsOtherRateNext() {
        newEngine(AAUDIO_FORMAT_PCM_I24_PACKED, RATE_96K)
        val current = sineWav("resample-int-current.wav", RATE_44K, 1)
        val next = sineWav("resample-int-next.wav", RATE_88K, 1)
        // The open happens in load(Current); a refusal is reported as a finding, not worked around.
        val openResult = NativeEngine.load(handle, SLOT_CURRENT, current.path, 0L, 1L, false)
        Log.i(TAG, "I24_PACKED 96000: load(Current) returned $openResult")
        assertEquals("fixed-rate I24_PACKED open refused", 0, openResult)
        assertEquals(0, NativeEngine.play(handle))
        SystemClock.sleep(300)
        val opened = info()
        Log.i(TAG, "I24_PACKED 96000: outputInfo ${describeInfo(opened)}")
        assertEquals("stream rate", RATE_96K, opened[0])
        assertEquals("stream format", AAUDIO_FORMAT_PCM_I24_PACKED, opened[2])

        val loadResult = NativeEngine.load(handle, SLOT_NEXT, next.path, 0L, 2L, false)
        Log.i(TAG, "I24_PACKED 96000: load(Next) returned $loadResult")
        assertEquals(0, loadResult)
        val startNs = SystemClock.elapsedRealtimeNanos()
        val samples = mutableListOf<Sample>()
        val events = mutableListOf<Triple<Long, Long, Long>>()
        var publishedAtMs = -1.0
        while (SystemClock.elapsedRealtimeNanos() - startNs < 4_000_000_000L) {
            val s = readSample(startNs)
            samples += s
            drainEvents(events)
            if (s.token == 2L && publishedAtMs < 0) publishedAtMs = s.atMs
            if (publishedAtMs >= 0 && s.atMs - publishedAtMs > 300) break
            SystemClock.sleep(10)
        }
        val after = info()
        drainEvents(events)
        Log.i(TAG, "I24_PACKED 96000: outputInfo after ${describeInfo(after)}")
        Log.i(TAG, "I24_PACKED 96000: samples ${describe(samples)}")
        Log.i(TAG, "I24_PACKED 96000: events (kind,token,code) = $events")

        assertTrue("token 2 never published: ${describe(samples)}", publishedAtMs >= 0)
        val notPlaying = samples.dropWhile { it.token != 1L }.filter { it.state != STATE_PLAYING }
        assertTrue("left Playing: ${describe(notPlaying)}", notPlaying.isEmpty())
        assertEquals("outputInfo changed across the advance", opened, after)
        assertTrue("plugin failure: $events", pluginFailures(events).isEmpty())
    }

    /**
     * Times a Current load of another rate while playing, with the position polled every
     * millisecond so the numbers compare with the baseline of an engine that follows the source.
     */
    private fun gapRun(outputRate: Int, fromRate: Int, toRate: Int, run: Int) {
        val from = sineWav("resample-gap-from-$fromRate.wav", fromRate, 5)
        val to = sineWav("resample-gap-to-$toRate.wav", toRate, 5)
        newEngine(AAUDIO_FORMAT_FLOAT, outputRate)
        assertEquals(0, NativeEngine.load(handle, SLOT_CURRENT, from.path, 0L, 1L, false))
        assertEquals(0, NativeEngine.play(handle))
        SystemClock.sleep(800)
        val before = info()
        val startNs = SystemClock.elapsedRealtimeNanos()
        val result = NativeEngine.load(handle, SLOT_CURRENT, to.path, 0L, 2L, false)
        val returnedMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1e6
        var firstToken2Ms = -1.0
        var firstAdvanceMs = -1.0
        var frameAtAdvance = -1L
        var prevFrame = -1L
        while (firstAdvanceMs < 0) {
            val s = readSample(startNs)
            if (s.atMs > 5_000) break
            if (s.token == 2L) {
                if (firstToken2Ms < 0) firstToken2Ms = s.atMs
                if (s.state == STATE_PLAYING) {
                    if (prevFrame >= 0 && s.frame > prevFrame) {
                        firstAdvanceMs = s.atMs
                        frameAtAdvance = s.frame
                    }
                    prevFrame = s.frame
                }
            }
            SystemClock.sleep(1)
        }
        val after = info()
        // The position frame is in target-file frames; the derived start is when the counter
        // would have read 0 if it counts the new track's audio at a constant rate.
        val derivedStartMs = firstAdvanceMs - frameAtAdvance * 1000.0 / toRate
        Log.i(
            TAG,
            "GAP out=$outputRate $fromRate->$toRate run=$run loadResult=$result " +
                "loadReturnedMs=%.1f firstToken2Ms=%.1f advMs=%.1f frameAtAdv=$frameAtAdvance derivedStartMs=%.1f "
                    .format(returnedMs, firstToken2Ms, firstAdvanceMs, derivedStartMs) +
                "infoBefore=[${describeInfo(before)}] infoAfter=[${describeInfo(after)}]",
        )
        assertEquals(0, result)
        assertTrue("token 2 never advanced", firstAdvanceMs >= 0)
        if (outputRate != 0) {
            assertEquals("outputInfo changed across the load", before, after)
        } else {
            assertEquals("stream rate after the load", toRate, after[0])
        }
        NativeEngine.destroy(handle)
        handle = 0L
        from.delete()
        to.delete()
    }

    @Test
    fun otherRateCurrentLoadTimes() {
        val rate = probedRate()
        for (run in 1..GAP_RUNS) {
            gapRun(0, RATE_44K, RATE_48K, run)
            gapRun(rate, RATE_44K, RATE_48K, run)
            gapRun(0, RATE_44K, RATE_44K, run)
        }
        Log.i(TAG, "GAPS_DONE rate=$rate")
    }

    @Test
    fun soakForCpuMeasurement() {
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("resampleSoak")
        assumeTrue("resampleSoak is not fixed or follow", mode == "fixed" || mode == "follow")
        val seconds = args.getString("resampleSoakSeconds")?.toIntOrNull() ?: 60
        val rate = if (mode == "fixed") probedRate() else 0
        newEngine(AAUDIO_FORMAT_FLOAT, rate)
        val wav = sineWav("resample-soak.wav", RATE_44K, 5)
        Log.i(TAG, "SOAK start pid=${Process.myPid()} mode=$mode rate=$rate seconds=$seconds")
        assertEquals(0, NativeEngine.load(handle, SLOT_CURRENT, wav.path, 0L, 1L, false))
        assertEquals(0, NativeEngine.play(handle))

        // Chain the same file through the Next slot so the stream never drains.
        var queuedToken = 1L
        var plays = 0
        val startNs = SystemClock.elapsedRealtimeNanos()
        while (SystemClock.elapsedRealtimeNanos() - startNs < seconds * 1_000_000_000L) {
            val s = readSample(startNs)
            if (s.token == queuedToken) {
                queuedToken++
                plays++
                assertEquals(0, NativeEngine.load(handle, SLOT_NEXT, wav.path, 0L, queuedToken, false))
            }
            SystemClock.sleep(50)
        }
        Log.i(TAG, "SOAK end pid=${Process.myPid()} mode=$mode rate=$rate tracks=$plays info=[${describeInfo(info())}]")
    }

    private companion object {
        const val TAG = "MireliaResampleTest"
        const val CHANNELS = 2
        const val RATE_44K = 44_100
        const val RATE_48K = 48_000
        const val RATE_88K = 88_200
        const val RATE_96K = 96_000
        const val MIN_RATE = 8_000
        const val MAX_RATE = 768_000
        const val SLOT_CURRENT = 0
        const val SLOT_NEXT = 1
        const val STATE_PLAYING = 1L
        const val EVENT_ERROR = 7L
        // The engine's resampler plugin failure: playback continues with silence.
        const val CODE_PLUGIN_FAILURE = -11L
        const val POSITION_SIZE = 5
        const val EVENTS_SIZE = 64
        const val INFO_SIZE = 8
        const val PROBE_SIZE = 2
        const val GAP_RUNS = 5
        const val AAUDIO_FORMAT_FLOAT = 2
        const val AAUDIO_FORMAT_PCM_I24_PACKED = 3
    }
}
