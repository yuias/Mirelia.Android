package app.rly3h.mirelia.ui.settings

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rly3h.mirelia.R
import app.rly3h.mirelia.settings.SettingsStore
import app.rly3h.mirelia.ui.components.DetailScaffold
import app.rly3h.mirelia.ui.nav.OtherOutputSettings
import app.rly3h.mirelia.ui.nav.UsbDacSettings

@Composable
fun UsbDacSettingsRoute(onBack: () -> Unit) {
    val viewModel = settingsViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    UsbDacSettingsScreen(state, viewModel.actions(onOpen = {}, onBack = onBack))
}

@Composable
fun OtherOutputSettingsRoute(onBack: () -> Unit) {
    val viewModel = settingsViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    OtherOutputSettingsScreen(state, viewModel.actions(onOpen = {}, onBack = onBack))
}

/** The USB DAC picker whose dialog is open. */
private enum class UsbPicker { RATE, BITS }

/** Output rate and bit depth for a USB DAC, picked from what the connected DAC lists. */
@Composable
fun UsbDacSettingsScreen(state: SettingsState, actions: SettingsActions) {
    var picking by rememberSaveable { mutableStateOf<UsbPicker?>(null) }
    val usbDac = state.usbDac
    DetailScaffold(UsbDacSettings, actions.onBack) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item { PageTitle(R.string.usb_dac) }
            if (state.loaded) {
                item {
                    PickerRow(R.string.output_rate, rateText(state.shownUsbRate), enabled = usbDac != null) {
                        picking = UsbPicker.RATE
                    }
                }
                item {
                    PickerRow(R.string.bit_depth, bitsText(state.shownUsbBits), enabled = usbDac != null) {
                        picking = UsbPicker.BITS
                    }
                }
            }
        }
    }
    // The DAC can be unplugged while a dialog is open; the dialog is hidden until one is connected again.
    if (usbDac == null) return
    when (picking) {
        UsbPicker.RATE -> ChoiceDialog(
            title = R.string.output_rate,
            options = listOf(AUTO) + usbDac.rates,
            selected = state.shownUsbRate,
            label = { rateText(it) },
            onSelect = {
                picking = null
                actions.onSetUsbOutputRate(it)
            },
            onDismiss = { picking = null },
        )
        UsbPicker.BITS -> ChoiceDialog(
            title = R.string.bit_depth,
            options = listOf(AUTO) + usbDac.bits,
            selected = state.shownUsbBits,
            label = { bitsText(it) },
            onSelect = {
                picking = null
                actions.onSetUsbOutputBits(it)
            },
            onDismiss = { picking = null },
        )
        null -> Unit
    }
}

/**
 * Resampling in the app for every output other than a USB DAC. There is no bit depth: those
 * outputs go through the system mixer, which mixes in float.
 */
@Composable
fun OtherOutputSettingsScreen(state: SettingsState, actions: SettingsActions) {
    var picking by rememberSaveable { mutableStateOf(false) }
    DetailScaffold(OtherOutputSettings, actions.onBack) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item { PageTitle(R.string.other_outputs) }
            if (state.loaded) {
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.resample_in_app)) },
                        trailingContent = { Switch(checked = state.engineResampleOther, onCheckedChange = null) },
                        modifier = Modifier.toggleable(
                            value = state.engineResampleOther,
                            role = Role.Switch,
                            onValueChange = actions.onSetEngineResampleOther,
                        ),
                    )
                }
                item {
                    PickerRow(R.string.output_rate, otherRateText(state.otherOutputRate, state.otherAutoRate), enabled = state.engineResampleOther) {
                        picking = true
                    }
                }
            }
        }
    }
    if (picking) {
        ChoiceDialog(
            title = R.string.output_rate,
            options = listOf(AUTO) + SettingsStore.OTHER_OUTPUT_RATES,
            selected = state.otherOutputRate,
            label = { otherRateText(it, state.otherAutoRate) },
            onSelect = {
                picking = false
                actions.onSetOtherOutputRate(it)
            },
            onDismiss = { picking = false },
        )
    }
}
