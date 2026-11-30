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
 * - resampled: `44.1 → 48 kHz`, the stream rate then the hardware rate
 */
fun outputLabel(status: OutputStatus, bitPerfect: String): String? {
    val info = status.info ?: return null
    return when (status.path) {
        OutputPath.NONE -> null
        OutputPath.BIT_PERFECT -> status.plan?.let { "$bitPerfect · ${it.format.bits}/${kHz(info.sampleRate)}" }
        OutputPath.NATIVE_RATE -> "${kHz(info.sampleRate)} kHz"
        OutputPath.RESAMPLED -> "${kHz(info.sampleRate)} → ${kHz(info.hwSampleRate)} kHz"
    }
}

/** [hz] in kHz without a trailing `.0` (`44100` is `44.1`, `96000` is `96`), whatever the locale. */
private fun kHz(hz: Int): String = BigDecimal(hz).movePointLeft(3).stripTrailingZeros().toPlainString()
