package app.rly3h.mirelia.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEngineOutputStatusTest {
    private class Rig {
        val api = FakeEngineApi()
        val routing = FakeOutputRouting(api.calls)
        val h = EngineHarness(api, routing)

        fun mark() = api.calls.size

        fun after(mark: Int, vararg names: String) = api.calls.drop(mark).filter { it.name in names }

        fun play(token: Long, plan: OutputPlan = OutputPlan.DEFAULT, info: OutputInfo? = floatInfo) {
            routing.plan = { plan }
            api.outputInfo = info
            h.run { setCurrent(item(token), 0, true) }
        }
    }

    private fun volumes(r: Rig, mark: Int = 0) = r.after(mark, "setVolume").map { it.args.single() }

    @Test
    fun statusPublishedAfterLoad() {
        val r = Rig()
        r.play(1)

        assertEquals(listOf(OutputStatus(OutputPath.NATIVE_RATE, OutputPlan.DEFAULT, floatInfo)), r.h.listener.outputs)
        assertTrue(r.h.listener.log.isEmpty())
    }

    @Test
    fun unchangedStatusNotPublishedAgain() {
        val r = Rig()
        r.play(1)

        r.h.run { seekTo(5_000) }
        r.h.run { pause() }
        r.h.run { play() }
        // Another track on the same plan and read-back is the same status.
        r.h.run { setCurrent(item(2), 0, true) }

        assertEquals(1, r.h.listener.outputs.size)
    }

    @Test
    fun releasePublishesNone() {
        val r = Rig()
        r.play(1)
        r.h.run { pause() }

        r.h.scheduler.advanceBy(15_000)

        assertEquals(listOf("closeDevice"), r.after(0, "closeDevice").map { it.name })
        assertEquals(OutputPath.NATIVE_RATE, r.h.listener.outputs.first().path)
        assertEquals(listOf(OutputStatus.NONE), r.h.listener.outputs.drop(1))
    }

    @Test
    fun plannedReopenPublishesNoIntermediateNone() {
        val r = Rig()
        r.play(1)
        r.routing.plan = { bitPerfectPlan }
        r.api.outputInfo = bitPerfectInfo

        r.h.run { setCurrent(item(2), 0, true) }

        assertEquals(1, r.after(0, "closeDevice").size)
        assertEquals(
            listOf(OutputPath.NATIVE_RATE, OutputPath.BIT_PERFECT),
            r.h.listener.outputs.map { it.path },
        )
        assertEquals(OutputStatus(OutputPath.BIT_PERFECT, bitPerfectPlan, bitPerfectInfo), r.h.listener.outputs.last())
    }

    @Test
    fun bitPerfectPlanResetsGainBeforeStreamOpens() {
        val r = Rig()
        r.h.run { setVolume(0.2f) }
        assertEquals(listOf<Any?>(0.2f), volumes(r))
        val mark = r.mark()

        r.play(1, bitPerfectPlan, bitPerfectInfo)

        val seq = r.after(mark, "openDevice", "setVolume", "load")
        assertEquals(listOf("openDevice", "setVolume", "load"), seq.map { it.name })
        assertEquals(listOf<Any?>(1f), seq[1].args)
        assertEquals(0, seq[2].args[0])
    }

    @Test
    fun setVolumeNotForwardedOnBitPerfectPath() {
        val r = Rig()
        r.play(1, bitPerfectPlan, bitPerfectInfo)
        val mark = r.mark()

        r.h.run { setVolume(0.3f) }

        assertTrue(volumes(r, mark).isEmpty())
    }

    @Test
    fun storedGainAppliedWhenPathLeavesBitPerfect() {
        val r = Rig()
        r.play(1, bitPerfectPlan, bitPerfectInfo)
        r.h.run { setVolume(0.3f) }
        val mark = r.mark()

        r.play(2)

        val seq = r.after(mark, "load", "setVolume")
        assertEquals(listOf("load", "setVolume"), seq.map { it.name })
        assertEquals(listOf<Any?>(0.3f), seq[1].args)

        // The engine now has the stored gain, so a later load does not send it again.
        val again = r.mark()
        r.h.run { setCurrent(item(3), 0, true) }
        assertTrue(volumes(r, again).isEmpty())
        r.h.run { setVolume(0.6f) }
        assertEquals(listOf<Any?>(0.6f), volumes(r, again))
    }

    @Test
    fun bitPerfectPlanWithoutBitPerfectReadBackAppliesStoredGain() {
        val r = Rig()
        r.h.run { setVolume(0.2f) }
        val mark = r.mark()
        // The stream came up in another hardware format, so the mixer did not go bit-perfect.
        val readBack = bitPerfectInfo.copy(hwFormat = PcmFormat.I16.aaudio)

        r.play(1, bitPerfectPlan, readBack)

        assertEquals(OutputPath.NATIVE_RATE, r.h.listener.outputs.last().path)
        val seq = r.after(mark, "openDevice", "setVolume", "load")
        assertEquals(listOf("openDevice", "setVolume", "load", "setVolume"), seq.map { it.name })
        assertEquals(listOf<Any?>(1f, 0.2f), volumes(r, mark))
    }

    private companion object {
        const val USB = 7

        val floatInfo = OutputInfo(48_000, 2, PcmFormat.FLOAT.aaudio, 48_000, 2, PcmFormat.FLOAT.aaudio, 0)
        val bitPerfectInfo =
            OutputInfo(96_000, 2, PcmFormat.I24_PACKED.aaudio, 96_000, 2, PcmFormat.I24_PACKED.aaudio, USB)
        val bitPerfectPlan =
            OutputPlan(PcmFormat.I24_PACKED, USB, MixerEntry(96_000, 2, 3, PcmFormat.I24_PACKED, true))
    }
}
