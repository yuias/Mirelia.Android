package app.rly3h.mirelia.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playlist.M3uResolver
import app.rly3h.mirelia.settings.CharsetHint
import app.rly3h.mirelia.settings.RootRemap
import app.rly3h.mirelia.ui.components.DetailScaffold
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.Settings

class SettingsActions(
    val onBack: () -> Unit,
    /** Appends the remap, or replaces the one at the index when it is not null. */
    val onSaveRemap: (index: Int?, remap: RootRemap) -> Unit,
    val onDeleteRemap: (index: Int) -> Unit,
    val onSetCharsetHint: (CharsetHint) -> Unit,
    val onRescan: () -> Unit,
)

/** Binds [SettingsScreen] to a ViewModel that lives as long as the Settings back stack entry. */
@Composable
fun SettingsRoute(onBack: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<SettingsViewModel>(
        factory = viewModelFactory {
            initializer { SettingsViewModel(graph.settingsStore, graph.libraryScanner::scan) }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    SettingsScreen(
        state,
        SettingsActions(
            onBack = onBack,
            onSaveRemap = viewModel::saveRemap,
            onDeleteRemap = viewModel::deleteRemap,
            onSetCharsetHint = viewModel::setCharsetHint,
            onRescan = viewModel::rescan,
        ),
    )
}

// The index of the remap being edited; this stands for a new one.
private const val NEW_REMAP = -1

@Composable
fun SettingsScreen(state: SettingsState, actions: SettingsActions) {
    // Null while no dialog is open.
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var pickingHint by rememberSaveable { mutableStateOf(false) }
    DetailScaffold(Settings, actions.onBack) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item {
                Text(
                    stringResource(R.string.settings),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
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
        HintDialog(
            selected = state.charsetHint,
            onSelect = {
                pickingHint = false
                if (it != state.charsetHint) actions.onSetCharsetHint(it)
            },
            onDismiss = { pickingHint = false },
        )
    }
}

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

@Composable
private fun HintDialog(selected: CharsetHint, onSelect: (CharsetHint) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tag_encoding)) },
        text = {
            Column {
                CharsetHint.entries.forEach { hint ->
                    ListItem(
                        headlineContent = { Text(stringResource(hint.label)) },
                        leadingContent = { RadioButton(selected = hint == selected, onClick = null) },
                        modifier = Modifier.selectable(hint == selected, role = Role.RadioButton) { onSelect(hint) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
