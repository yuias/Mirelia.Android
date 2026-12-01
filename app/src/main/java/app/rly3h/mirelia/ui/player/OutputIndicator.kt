package app.rly3h.mirelia.ui.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.rly3h.mirelia.R
import app.rly3h.mirelia.engine.OutputPath
import app.rly3h.mirelia.engine.OutputStatus
import java.math.BigDecimal

internal const val OUTPUT_INDICATOR_TAG = "outputIndicator"

/** One line of small text for the output [status]; nothing while there is no stream. */
@Composable
fun OutputIndicator(status: OutputStatus, modifier: Modifier = Modifier) {
    val label = outputLabel(status, stringResource(R.string.bit_perfect)) ?: return
    Text(
        label,
        modifier.testTag(OUTPUT_INDICATOR_TAG),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The indicator text for [status], or null to show none. [bitPerfect] is the localized
 * "Bit-perfect" word.
 *
 * - bit-perfect: `Bit-perfect · 24/96`, the plan's bit count over the stream rate in kHz
 * - native rate: `96 kHz`
 * - resampled: every conversion as source → stream → hardware rate, a rate equal to the one
 *   before it dropped (`44.1 → 48 kHz`, `44.1 → 96 → 48 kHz`). The stream rate reads
 *   `bits/kHz` when the plan has a mixer (`44.1 → 24/96`). An unknown source rate (0) counts
 *   as the stream rate. The text never says "Bit-perfect", so it cannot be read as such.
 */
fun outputLabel(status: OutputStatus, bitPerfect: String): String? {
    val info = status.info ?: return null
    return when (status.path) {
        OutputPath.NONE -> null
        OutputPath.BIT_PERFECT -> status.plan?.let { "$bitPerfect · ${it.format.bits}/${kHz(info.sampleRate)}" }
        OutputPath.NATIVE_RATE -> "${kHz(info.sampleRate)} kHz"
        OutputPath.RESAMPLED -> {
            val source = status.sourceRate.takeIf { it > 0 } ?: info.sampleRate
            val streamBits = status.plan?.takeIf { it.mixer != null }?.format?.bits
            // Dedupe on the rate, not the text: `24/96` and a hardware `96` are the same rate.
            val steps = mutableListOf(source to kHz(source))
            for ((hz, text) in listOf(
                info.sampleRate to (streamBits?.let { "$it/${kHz(info.sampleRate)}" } ?: kHz(info.sampleRate)),
                info.hwSampleRate to kHz(info.hwSampleRate),
            )) {
                if (hz != steps.last().first) steps += hz to text
            }
            val label = steps.joinToString(" → ") { it.second }
            val (lastHz, lastText) = steps.last()
            if (lastText == kHz(lastHz)) "$label kHz" else label
        }
    }
}

/** [hz] in kHz without a trailing `.0` (`44100` is `44.1`, `96000` is `96`), whatever the locale. */
internal fun kHz(hz: Int): String = BigDecimal(hz).movePointLeft(3).stripTrailingZeros().toPlainString()
