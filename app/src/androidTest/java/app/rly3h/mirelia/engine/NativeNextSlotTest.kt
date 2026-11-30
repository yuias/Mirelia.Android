package app.rly3h.mirelia.engine

import android.content.Context
import android.os.SystemClock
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

/** Drives the Next slot and `skipToNext` of the native engine against the real AAudio stack. */
@RunWith(AndroidJUnit4::class)
class NativeNextSlotTest {
    private val files = mutableListOf<File>()
    private var handle = 0L

    @Before
    fun createEngine() {
        handle = NativeEngine.create()
        assertNotEquals(0L, handle)
        assertEquals(0, NativeEngine.setOutput(handle, AAUDIO_FORMAT_FLOAT, 0))
        assertEquals(0, NativeEngine.openDevice(handle))
    }

    @After
    fun destroyEngine() {
        if (handle != 0L) NativeEngine.destroy(handle)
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

    private class Sample(val atMs: Long, val state: Long, val token: Long, val frame: Long)

    private fun readSample(startNs: Long): Sample {
        val out = LongArray(POSITION_SIZE)
        NativeEngine.position(handle, out)
        return Sample((SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000, out[0], out[1], out[2])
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
        return points.joinToString(" ") { "[${it.atMs}ms st=${it.state} tok=${it.token} fr=${it.frame}]" }
    }

    @Test
    fun sameFormatNextAdvancesWithoutLeavingPlaying() {
        val a = sineWav("next-slot-a.wav", SAMPLE_RATE, 1)
        val b = sineWav("next-slot-b.wav", SAMPLE_RATE, 1)
        assertEquals(0, NativeEngine.load(handle, SLOT_CURRENT, a.path, 0L, 1L, false))
        assertEquals(0, NativeEngine.play(handle))
        assertEquals(0, NativeEngine.load(handle, SLOT_NEXT, b.path, 0L, 2L, false))

        val startNs = SystemClock.elapsedRealtimeNanos()
        val samples = mutableListOf<Sample>()
        val events = mutableListOf<Triple<Long, Long, Long>>()
        var publishedAtMs = -1L
        while (SystemClock.elapsedRealtimeNanos() - startNs < 4_000_000_000L) {
            val s = readSample(startNs)
            samples += s
            drainEvents(events)
            if (s.token == 2L && publishedAtMs < 0) publishedAtMs = s.atMs
            // Keep sampling a little after the advance to see that nothing leaves Playing.
            if (publishedAtMs >= 0 && s.atMs - publishedAtMs > 300) break
            SystemClock.sleep(10)
        }
        drainEvents(events)
        Log.i(TAG, "same-format next: samples ${describe(samples)}")
        Log.i(TAG, "same-format next: events (kind,token,code) = $events")

        assertTrue("token 2 never published: ${describe(samples)}", publishedAtMs >= 0)
        // The engine reports Stalled between play() and the first render, before token 1 is
        // published; the advance is what is under test, so the window starts at token 1.
        val notPlaying = samples.dropWhile { it.token != 1L }.filter { it.state != STATE_PLAYING }
        assertTrue("left Playing: ${describe(notPlaying)}", notPlaying.isEmpty())
        assertTrue("no TrackStarted for token 2: $events", events.any { it.first == EVENT_TRACK_STARTED && it.second == 2L })
    }

    @Test
    fun otherRateNextIsRejected() {
        val a = sineWav("next-slot-a.wav", SAMPLE_RATE, 1)
        val b48 = sineWav("next-slot-b-48k.wav", SAMPLE_RATE_48K, 1)
        assertEquals(0, NativeEngine.load(handle, SLOT_CURRENT, a.path, 0L, 1L, false))
        val result = NativeEngine.load(handle, SLOT_NEXT, b48.path, 0L, 2L, false)
        Log.i(TAG, "other-rate next: load(Next) returned $result")
        assertEquals(RESULT_UNSUPPORTED, result)
    }

    @Test
    fun skipToNextWhilePlaying() {
        val a = sineWav("next-slot-a.wav", SAMPLE_RATE, 5)
        val b = sineWav("next-slot-b.wav", SAMPLE_RATE, 3)
        assertEquals(0, NativeEngine.load(handle, SLOT_CURRENT, a.path, 0L, 1L, false))
        assertEquals(0, NativeEngine.play(handle))
        SystemClock.sleep(300)
        assertEquals(0, NativeEngine.load(handle, SLOT_NEXT, b.path, 0L, 2L, false))
        SystemClock.sleep(200)

        val startNs = SystemClock.elapsedRealtimeNanos()
        val before = readSample(startNs)
        val result = NativeEngine.skipToNext(handle)
        val samples = sampleFor(startNs, 500)
        val events = mutableListOf<Triple<Long, Long, Long>>()
        drainEvents(events)
        Log.i(TAG, "skip while playing: before=${describe(listOf(before))} skipToNext=$result")
        Log.i(TAG, "skip while playing: samples ${describe(samples)}")
        Log.i(TAG, "skip while playing: events (kind,token,code) = $events")

        assertEquals(0, result)
        assertTrue(
            "token 2 never published while playing: ${describe(samples)}",
            samples.any { it.token == 2L && it.state == STATE_PLAYING },
        )
    }

    @Test
    fun skipToNextWhilePaused() {
        val a = sineWav("next-slot-a.wav", SAMPLE_RATE, 5)
        val b = sineWav("next-slot-b.wav", SAMPLE_RATE, 3)
        assertEquals(0, NativeEngine.load(handle, SLOT_CURRENT, a.path, 0L, 1L, false))
        assertEquals(0, NativeEngine.play(handle))
        SystemClock.sleep(300)
        assertEquals(0, NativeEngine.pause(handle))
        assertEquals(0, NativeEngine.load(handle, SLOT_NEXT, b.path, 0L, 2L, false))
        SystemClock.sleep(200)

        val startNs = SystemClock.elapsedRealtimeNanos()
        val before = readSample(startNs)
        val result = NativeEngine.skipToNext(handle)
        val paused = sampleFor(startNs, 500)
        // A resume shows whether the skip took effect even though the paused engine published nothing.
        val playResult = NativeEngine.play(handle)
        val resumed = sampleFor(startNs, 1_000)
        val events = mutableListOf<Triple<Long, Long, Long>>()
        drainEvents(events)
        Log.i(TAG, "skip while paused: before=${describe(listOf(before))} skipToNext=$result play=$playResult")
        Log.i(TAG, "skip while paused: 500 ms after skip ${describe(paused)}")
        Log.i(TAG, "skip while paused: after play() ${describe(resumed)}")
        Log.i(TAG, "skip while paused: events (kind,token,code) = $events")
    }

    /** Samples the position every 10 ms until [untilMs] have passed since [startNs]. */
    private fun sampleFor(startNs: Long, untilMs: Long): List<Sample> {
        val samples = mutableListOf<Sample>()
        while (true) {
            val s = readSample(startNs)
            if (s.atMs >= untilMs) break
            samples += s
            SystemClock.sleep(10)
        }
        return samples
    }

    private companion object {
        const val TAG = "MireliaNextSlotTest"
        const val SAMPLE_RATE = 44_100
        const val SAMPLE_RATE_48K = 48_000
        const val CHANNELS = 2
        const val SLOT_CURRENT = 0
        const val SLOT_NEXT = 1
        const val STATE_PLAYING = 1L
        const val EVENT_TRACK_STARTED = 2L
        const val POSITION_SIZE = 5
        const val EVENTS_SIZE = 64
        const val RESULT_UNSUPPORTED = -2
        const val AAUDIO_FORMAT_FLOAT = 2
    }
}
