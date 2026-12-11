package app.rly3h.mirelia.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.NavKey
import app.rly3h.mirelia.BuildConfig
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playlist.M3uResolver
import app.rly3h.mirelia.settings.CharsetHint
import app.rly3h.mirelia.settings.RootRemap
import app.rly3h.mirelia.ui.components.DetailScaffold
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.Licenses
import app.rly3h.mirelia.ui.nav.OtherOutputSettings
import app.rly3h.mirelia.ui.nav.Settings
import app.rly3h.mirelia.ui.nav.UsbDacSettings
import app.rly3h.mirelia.ui.player.kHz

class SettingsActions(
    val onOpen: (NavKey) -> Unit,
    val onBack: () -> Unit,
    /** Appends the remap, or replaces the one at the index when it is not null. */
    val onSaveRemap: (index: Int?, remap: RootRemap) -> Unit,
    val onDeleteRemap: (index: Int) -> Unit,
    val onSetCharsetHint: (CharsetHint) -> Unit,
    val onRescan: () -> Unit,
    val onSetUsbOutputRate: (Int) -> Unit,
    val onSetUsbOutputBits: (Int) -> Unit,
    val onSetEngineResampleOther: (Boolean) -> Unit,
    val onSetOtherOutputRate: (Int) -> Unit,
)

internal fun SettingsViewModel.actions(onOpen: (NavKey) -> Unit, onBack: () -> Unit) = SettingsActions(
    onOpen = onOpen,
    onBack = onBack,
    onSaveRemap = ::saveRemap,
    onDeleteRemap = ::deleteRemap,
    onSetCharsetHint = ::setCharsetHint,
    onRescan = ::rescan,
    onSetUsbOutputRate = ::setUsbOutputRate,
    onSetUsbOutputBits = ::setUsbOutputBits,
    onSetEngineResampleOther = ::setEngineResampleOther,
    onSetOtherOutputRate = ::setOtherOutputRate,
)

/**
 * The ViewModel of one settings page. Each page is its own back stack entry and so gets its own
 * instance; they all read the same stores.
 */
@Composable
internal fun settingsViewModel(): SettingsViewModel {
    val graph = appGraph()
    return viewModel<SettingsViewModel>(
        factory = viewModelFactory {
            initializer { SettingsViewModel(graph.settingsStore, graph.usbDacOptions(), graph.libraryScanner::scan, graph.otherAutoRate()) }
        },
    )
}

@Composable
fun SettingsRoute(onOpen: (NavKey) -> Unit, onBack: () -> Unit) {
    val viewModel = settingsViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    SettingsScreen(state, viewModel.actions(onOpen, onBack), version = "${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_HASH})")
}

// The index of the remap being edited; this stands for a new one.
private const val NEW_REMAP = -1

/** [version] is shown at the end, after the app name. */
@Composable
fun SettingsScreen(state: SettingsState, actions: SettingsActions, version: String) {
    // Null while no dialog is open.
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var pickingHint by rememberSaveable { mutableStateOf(false) }
    DetailScaffold(Settings, actions.onBack) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item { PageTitle(R.string.settings) }
            if (state.loaded) {
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.add_remap)) },
                        modifier = Modifier.clickable { editing = NEW_REMAP },
                    )
                }
                itemsIndexed(state.remaps) { index, remap ->
                    ListItem(
                        headlineContent = { Text(remap.from, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text("→ " + remap.to, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingContent = {
                            IconButton(onClick = { actions.onDeleteRemap(index) }) {
                                Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete))
                            }
                        },
                        modifier = Modifier.clickable { editing = index },
                    )
                }
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.tag_encoding)) },
                        supportingContent = { Text(stringResource(state.charsetHint.label)) },
                        modifier = Modifier.clickable { pickingHint = true },
                    )
                }
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.rescan_library)) },
                        trailingContent = if (state.scanning) {
                            { CircularProgressIndicator(Modifier.size(24.dp)) }
                        } else {
                            null
                        },
                        modifier = Modifier.clickable(enabled = !state.scanning, onClick = actions.onRescan),
                    )
                }
                item {
                    PageRow(
                        R.string.usb_dac,
                        stringResource(R.string.summary_pair, rateText(state.shownUsbRate), bitsText(state.shownUsbBits)),
                    ) { actions.onOpen(UsbDacSettings) }
                }
                item {
                    val summary = if (state.engineResampleOther) {
                        stringResource(R.string.summary_pair, stringResource(R.string.on), otherRateText(state.otherOutputRate, state.otherAutoRate))
                    } else {
                        stringResource(R.string.off)
                    }
                    PageRow(R.string.other_outputs, summary) { actions.onOpen(OtherOutputSettings) }
                }
                item { PageRow(R.string.licenses, summary = null) { actions.onOpen(Licenses) } }
                item {
                    Text(
                        stringResource(R.string.app_version, stringResource(R.string.app_name), version),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    )
                }
            }
        }
    }
    editing?.let { index ->
        val initial = state.remaps.getOrNull(index)
        RemapDialog(
            title = if (initial == null) R.string.add_remap else R.string.edit_remap,
            initial = initial ?: RootRemap("", ""),
            onSave = {
                editing = null
                actions.onSaveRemap(index.takeIf { initial != null }, it)
            },
            onDismiss = { editing = null },
        )
    }
    if (pickingHint) {
        ChoiceDialog(
            title = R.string.tag_encoding,
            options = CharsetHint.entries,
            selected = state.charsetHint,
            label = { stringResource(it.label) },
            onSelect = {
                pickingHint = false
                if (it != state.charsetHint) actions.onSetCharsetHint(it)
            },
            onDismiss = { pickingHint = false },
        )
    }
}

/** A row that opens another settings page, with that page's current values under [label]. */
@Composable
private fun PageRow(@StringRes label: Int, summary: String?, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = summary?.let { { Text(it) } },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/**
 * The USB values the screens show. Without a DAC the saved value is shown (and cannot be changed).
 * With one, a saved value it does not list plays as Auto, so that is what is shown; the value
 * stays stored.
 */
internal val SettingsState.shownUsbRate: Int
    get() = if (usbDac == null || usbOutputRate in usbDac.rates) usbOutputRate else AUTO

internal val SettingsState.shownUsbBits: Int
    get() = if (usbDac == null || usbOutputBits in usbDac.bits) usbOutputBits else AUTO

// The stored value for Auto, in rates and bit depths alike.
internal const val AUTO = 0

/** The headline at the top of a settings page; the bar above it has no title. */
@Composable
internal fun PageTitle(@StringRes title: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
internal fun rateText(hz: Int) = if (hz == AUTO) stringResource(R.string.auto) else stringResource(R.string.rate_khz, kHz(hz))

/** [rateText], with Auto showing the rate it resolves to ([autoRate]) when that is known. */
@Composable
internal fun otherRateText(hz: Int, autoRate: Int) =
    if (hz == AUTO && autoRate > 0) stringResource(R.string.auto_rate, kHz(autoRate)) else rateText(hz)

@Composable
internal fun bitsText(bits: Int) = if (bits == AUTO) stringResource(R.string.auto) else stringResource(R.string.bits_value, bits)

/** A row showing [value] under [label] that opens a picker; dimmed and inert when not [enabled]. */
@Composable
internal fun PickerRow(@StringRes label: Int, value: String, enabled: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = { Text(value) },
        modifier = Modifier.alpha(if (enabled) 1f else DISABLED_ALPHA).clickable(enabled = enabled, onClick = onClick),
    )
}

private const val DISABLED_ALPHA = 0.38f

@get:StringRes
private val CharsetHint.label: Int
    get() = when (this) {
        CharsetHint.AUTO -> R.string.hint_auto
        CharsetHint.JAPANESE -> R.string.hint_japanese
        CharsetHint.CHINESE_SIMPLIFIED -> R.string.hint_chinese_simplified
        CharsetHint.CHINESE_TRADITIONAL -> R.string.hint_chinese_traditional
        CharsetHint.KOREAN -> R.string.hint_korean
        CharsetHint.CYRILLIC -> R.string.hint_cyrillic
        CharsetHint.WESTERN -> R.string.hint_western
    }

/**
 * Edits one remap. Below the fields, a sample path under the folder to replace shows where the
 * remap sends it. An invalid remap shows its error on Save, not while typing.
 */
@Composable
private fun RemapDialog(@StringRes title: Int, initial: RootRemap, onSave: (RootRemap) -> Unit, onDismiss: () -> Unit) {
    var from by rememberSaveable { mutableStateOf(initial.from) }
    var to by rememberSaveable { mutableStateOf(initial.to) }
    var error by rememberSaveable { mutableStateOf<RemapError?>(null) }
    val remap = RootRemap(from, to)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = from,
                    onValueChange = {
                        from = it
                        error = null
                    },
                    label = { Text(stringResource(R.string.remap_from)) },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(stringResource(it.message)) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = to,
                    onValueChange = {
                        to = it
                        error = null
                    },
                    label = { Text(stringResource(R.string.remap_to)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                val preview = remember(from, to) { remapPreview(remap) }
                if (preview != null) {
                    Column(Modifier.padding(top = 16.dp)) {
                        Text(preview.first, style = MaterialTheme.typography.bodySmall)
                        Text("→ " + preview.second, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    error = validateRemap(remap)
                    if (error == null) onSave(remap)
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A sample file under [remap]'s folder and the path the remap sends it to; null for a remap that matches nothing. */
private fun remapPreview(remap: RootRemap): Pair<String, String>? {
    if (validateRemap(remap) != null) return null
    val separator = if ('\\' in remap.from) '\\' else '/'
    val sample = remap.from.trimEnd('/', '\\') + "${separator}Artist${separator}Album${separator}Track.flac"
    return M3uResolver.remap(sample, listOf(remap))?.let { sample to it }
}

/** A single-choice dialog: picking an option reports it, and Close leaves the choice as it was. */
@Composable
internal fun <T> ChoiceDialog(
    @StringRes title: Int,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            // The longest list is seven rows, which does not fit a landscape screen.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { option ->
                    ListItem(
                        headlineContent = { Text(label(option)) },
                        leadingContent = { RadioButton(selected = option == selected, onClick = null) },
                        modifier = Modifier.selectable(option == selected, role = Role.RadioButton) { onSelect(option) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
