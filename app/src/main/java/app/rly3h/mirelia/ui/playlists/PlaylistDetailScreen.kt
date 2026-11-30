package app.rly3h.mirelia.ui.playlists

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.ui.components.DetailScaffold
import app.rly3h.mirelia.ui.components.MenuAction
import app.rly3h.mirelia.ui.components.OverflowMenu
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.components.PlayShuffleButtons
import app.rly3h.mirelia.ui.components.SongListItem
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.PlaylistDetail

/**
 * [onDelete] is called when the delete is confirmed; [onBack] is what the back button does.
 * [onMove] takes indices into the track list.
 */
class PlaylistDetailActions(
    val onPlay: PlayPaths,
    val onBack: () -> Unit,
    val onRename: (name: String) -> Unit,
    val onDelete: () -> Unit,
    val onRemove: (index: Int) -> Unit,
    val onMove: (from: Int, to: Int) -> Unit,
)

/** Binds [PlaylistDetailScreen] to a ViewModel that lives as long as this back stack entry. */
@Composable
fun PlaylistDetailRoute(key: PlaylistDetail, onPlay: PlayPaths, onBack: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<PlaylistDetailViewModel>(
        factory = viewModelFactory { initializer { PlaylistDetailViewModel(key.id, graph.playlistRepository) } },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    PlaylistDetailScreen(
        key,
        state,
        PlaylistDetailActions(
            onPlay = onPlay,
            onBack = onBack,
            onRename = viewModel::rename,
            onDelete = { viewModel.delete(onDeleted = onBack) },
            onRemove = viewModel::removeAt,
            onMove = viewModel::move,
        ),
    )
}

@Composable
fun PlaylistDetailScreen(key: PlaylistDetail, state: PlaylistDetailState, actions: PlaylistDetailActions) {
    val playlist = state.playlist
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    DetailScaffold(
        key,
        actions.onBack,
        actions = {
            if (playlist != null) {
                OverflowMenu(
                    listOf(
                        MenuAction(R.string.rename_action) { renaming = true },
                        MenuAction(R.string.delete_action) { deleting = true },
                    ),
                )
            }
        },
    ) { padding ->
        val tracks = state.tracks
        val paths = remember(tracks) { tracks.orEmpty().map { it.path } }
        LazyColumn(Modifier.padding(padding)) {
            // A playlist that is gone leaves only the back button.
            if (tracks == null || playlist == null) return@LazyColumn
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(playlist.name, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        pluralStringResource(R.plurals.song_count, tracks.size, tracks.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item { PlayShuffleButtons(paths, actions.onPlay) }
            // The same track can be listed twice, so rows are told apart by their index.
            itemsIndexed(tracks) { index, track ->
                SongListItem(
                    track,
                    onClick = { actions.onPlay(paths, index, false) },
                    trailing = {
                        OverflowMenu(
                            listOfNotNull(
                                MenuAction(R.string.move_up) { actions.onMove(index, index - 1) }.takeIf { index > 0 },
                                MenuAction(R.string.move_down) { actions.onMove(index, index + 1) }
                                    .takeIf { index < tracks.lastIndex },
                                MenuAction(R.string.remove_from_playlist) { actions.onRemove(index) },
                            ),
                        )
                    },
                )
            }
        }
    }
    if (playlist != null && renaming) {
        PlaylistNameDialog(
            title = R.string.rename_playlist,
            initialName = playlist.name,
            confirm = R.string.rename,
            onConfirm = {
                renaming = false
                actions.onRename(it)
            },
            onDismiss = { renaming = false },
        )
    }
    if (playlist != null && deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.delete_playlist)) },
            text = { Text(playlist.name) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        actions.onDelete()
                    },
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
