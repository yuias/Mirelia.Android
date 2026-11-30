package app.rly3h.mirelia.ui.playlists

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playlist.PlaylistItem
import app.rly3h.mirelia.ui.components.ArtworkThumb
import app.rly3h.mirelia.ui.components.TabScaffold
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.Playlists

class PlaylistsActions(
    val onOpen: (playlistId: Long) -> Unit,
    val onCreate: (name: String) -> Unit,
    val onOpenSettings: () -> Unit,
)

/** Binds [PlaylistsScreen] to its ViewModel, which lives as long as the Playlists back stack entry. */
@Composable
fun PlaylistsRoute(onOpenPlaylist: (Long) -> Unit, onOpenSettings: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<PlaylistsViewModel>(
        factory = viewModelFactory { initializer { PlaylistsViewModel(graph.playlistRepository) } },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    PlaylistsScreen(state, PlaylistsActions(onOpenPlaylist, { viewModel.create(it) }, onOpenSettings))
}

/** The internal playlists, with a first row that creates one. */
@Composable
fun PlaylistsScreen(state: PlaylistsState, actions: PlaylistsActions) {
    var creating by rememberSaveable { mutableStateOf(false) }
    TabScaffold(R.string.tab_playlists, Playlists, actions.onOpenSettings) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item { NewPlaylistRow(onClick = { creating = true }) }
            items(state.playlists.orEmpty(), key = { it.id }) { playlist ->
                PlaylistRow(playlist, onClick = { actions.onOpen(playlist.id) })
            }
        }
    }
    if (creating) {
        PlaylistNameDialog(
            title = R.string.new_playlist,
            initialName = "",
            confirm = R.string.create,
            onConfirm = {
                creating = false
                actions.onCreate(it)
            },
            onDismiss = { creating = false },
        )
    }
}

@Composable
internal fun NewPlaylistRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    ListItem(
        headlineContent = { Text(stringResource(R.string.new_playlist)) },
        leadingContent = { ArtworkThumb(null, Modifier.size(48.dp), placeholder = R.drawable.ic_add) },
        modifier = modifier.clickable(onClick = onClick),
    )
}

@Composable
internal fun PlaylistRow(playlist: PlaylistItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    ListItem(
        headlineContent = { Text(playlist.name, maxLines = 1) },
        supportingContent = {
            Text(pluralStringResource(R.plurals.song_count, playlist.trackCount, playlist.trackCount))
        },
        leadingContent = {
            ArtworkThumb(null, Modifier.size(48.dp), placeholder = R.drawable.ic_queue_music)
        },
        modifier = modifier.clickable(onClick = onClick),
    )
}

/** Asks for a playlist name; the confirm button stays disabled while the name is blank. */
@Composable
internal fun PlaylistNameDialog(
    @StringRes title: Int,
    initialName: String,
    @StringRes confirm: Int,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    val valid = name.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(name.trim()) }),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim()) }, enabled = valid) { Text(stringResource(confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
