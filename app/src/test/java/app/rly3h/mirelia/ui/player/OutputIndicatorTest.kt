package app.rly3h.mirelia.ui.player

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.rly3h.mirelia.engine.MixerEntry
import app.rly3h.mirelia.engine.OutputInfo
import app.rly3h.mirelia.engine.OutputPath
import app.rly3h.mirelia.engine.OutputPlan
import app.rly3h.mirelia.engine.OutputStatus
import app.rly3h.mirelia.engine.PcmFormat
import app.rly3h.mirelia.playback.PlayerUiState
import app.rly3h.mirelia.ui.theme.MireliaTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OutputIndicatorTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun info(rate: Int, hwRate: Int = rate) = OutputInfo(rate, 2, 1, hwRate, 2, 1, 7)

    private fun bitPerfect(format: PcmFormat, rate: Int) = OutputStatus(
        OutputPath.BIT_PERFECT,
        OutputPlan(format, 7, MixerEntry(rate, 2, 3, format, bitPerfect = true)),
        info(rate),
    )

    @Test
    fun bitPerfectLabelShowsBitsAndRate() {
        assertEquals("Bit-perfect · 24/96", outputLabel(bitPerfect(PcmFormat.I24_PACKED, 96_000), "Bit-perfect"))
        assertEquals("Bit-perfect · 16/44.1", outputLabel(bitPerfect(PcmFormat.I16, 44_100), "Bit-perfect"))
        assertEquals("Bit-perfect · 24/88.2", outputLabel(bitPerfect(PcmFormat.I24_PACKED, 88_200), "Bit-perfect"))
    }

    @Test
    fun nativeRateLabelShowsRateOnly() {
        assertEquals("96 kHz", outputLabel(OutputStatus(OutputPath.NATIVE_RATE, OutputPlan.DEFAULT, info(96_000)), "Bit-perfect"))
        assertEquals("44.1 kHz", outputLabel(OutputStatus(OutputPath.NATIVE_RATE, OutputPlan.DEFAULT, info(44_100)), "Bit-perfect"))
    }

    @Test
    fun resampledLabelShowsBothRates() {
        val status = OutputStatus(OutputPath.RESAMPLED, OutputPlan.DEFAULT, info(44_100, hwRate = 48_000))
        assertEquals("44.1 → 48 kHz", outputLabel(status, "Bit-perfect"))
    }

    @Test
    fun engineResampledLabelShowsSourceThenHardwareRate() {
        val status = OutputStatus(OutputPath.RESAMPLED, OutputPlan.DEFAULT, info(48_000), sourceRate = 44_100)
        assertEquals("44.1 → 48 kHz", outputLabel(status, "Bit-perfect"))
    }

    @Test
    fun fixedRateLabelShowsEveryConversion() {
        val status = OutputStatus(OutputPath.RESAMPLED, OutputPlan.DEFAULT, info(96_000, hwRate = 48_000), sourceRate = 44_100)
        assertEquals("44.1 → 96 → 48 kHz", outputLabel(status, "Bit-perfect"))
    }

    @Test
    fun usbResampledLabelShowsTargetEntry() {
        val entry = MixerEntry(96_000, 2, 3, PcmFormat.I24_PACKED, bitPerfect = true)
        val plan = OutputPlan(PcmFormat.I24_PACKED, 7, entry, engineResample = true, fixedRate = 96_000)
        val status = OutputStatus(OutputPath.RESAMPLED, plan, info(96_000), sourceRate = 44_100)
        assertEquals("44.1 → 24/96", outputLabel(status, "Bit-perfect"))
    }

    @Test
    fun passthroughMixerWithOtherHardwareRateKeepsTwoRates() {
        val entry = MixerEntry(44_100, 2, 3, PcmFormat.I16, bitPerfect = true)
        val status = OutputStatus(OutputPath.RESAMPLED, OutputPlan(PcmFormat.I16, 7, entry), info(44_100, hwRate = 48_000))
        assertEquals("44.1 → 48 kHz", outputLabel(status, "Bit-perfect"))
    }

    @Test
    fun mixerStreamRateBeforeAnotherHardwareRateKeepsTheUnit() {
        val entry = MixerEntry(96_000, 2, 3, PcmFormat.I24_PACKED, bitPerfect = true)
        val plan = OutputPlan(PcmFormat.I24_PACKED, 7, entry, engineResample = true, fixedRate = 96_000)
        val status = OutputStatus(OutputPath.RESAMPLED, plan, info(96_000, hwRate = 48_000), sourceRate = 44_100)
        assertEquals("44.1 → 24/96 → 48 kHz", outputLabel(status, "Bit-perfect"))
    }

    @Test
    fun labelIgnoresTheDefaultLocale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("Bit-perfect · 16/44.1", outputLabel(bitPerfect(PcmFormat.I16, 44_100), "Bit-perfect"))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun noLabelWithoutStream() {
        assertNull(outputLabel(OutputStatus.NONE, "Bit-perfect"))
        assertNull(outputLabel(OutputStatus(OutputPath.NONE, OutputPlan.DEFAULT, info(44_100)), "Bit-perfect"))
        // A path that claims a stream without its read-back, or bit-perfect without a plan, shows nothing.
        assertNull(outputLabel(OutputStatus(OutputPath.NATIVE_RATE, OutputPlan.DEFAULT, null), "Bit-perfect"))
        assertNull(outputLabel(OutputStatus(OutputPath.BIT_PERFECT, null, info(44_100)), "Bit-perfect"))
    }

    private fun setIndicator(status: OutputStatus) {
        compose.setContent { MireliaTheme { OutputIndicator(status) } }
    }

    @Test
    fun showsLabelFromTheStringResource() {
        setIndicator(bitPerfect(PcmFormat.I16, 44_100))
        compose.onNodeWithTag(OUTPUT_INDICATOR_TAG).assertTextEquals("Bit-perfect · 16/44.1")
    }

    @Test
    fun hiddenWithoutStream() {
        setIndicator(OutputStatus.NONE)
        compose.onNodeWithTag(OUTPUT_INDICATOR_TAG).assertDoesNotExist()
    }

    @Test
    fun playerScreenShowsTheIndicatorOnlyWithAStream() {
        var status by mutableStateOf(OutputStatus.NONE)
        compose.setContent {
            MireliaTheme { PlayerScreen(PlayerUiState(hasMedia = true), PlayerActions(), {}, outputStatus = status, nowElapsedMs = { 0L }) }
        }
        compose.onNodeWithTag(OUTPUT_INDICATOR_TAG).assertDoesNotExist()

        status = bitPerfect(PcmFormat.I24_PACKED, 96_000)

        compose.onNodeWithTag(OUTPUT_INDICATOR_TAG).assertTextEquals("Bit-perfect · 24/96")
    }
}
