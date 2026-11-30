package app.rly3h.mirelia.ui.playlists

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playlist.PlaylistItem
import app.rly3h.mirelia.ui.components.appGraph

/** Shows the add-to-playlist sheet for the tracks with these ids; screens take it as a parameter so tests can replace it. */
typealias AddToPlaylistSlot = @Composable (trackIds: List<Long>, onDismiss: () -> Unit) -> Unit

/**
 * A bottom sheet that adds [trackIds] to a playlist the user picks, or to a new one. It calls
 * [onDismiss] when it is closed, with or without a choice. Compose it only while it is open.
 */
@Composable
fun AddToPlaylistSheet(trackIds: List<Long>, onDismiss: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<PlaylistsViewModel>(
        factory = viewModelFactory { initializer { PlaylistsViewModel(graph.playlistRepository) } },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    AddToPlaylistSheetContent(
        playlists = state.playlists.orEmpty(),
        onPick = { viewModel.addTracks(it, trackIds) },
        onCreate = { viewModel.create(it, trackIds) },
        onDismiss = onDismiss,
    )
}

/** The stateless sheet: [onPick] or [onCreate] runs first, then [onDismiss]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheetContent(
    playlists: List<PlaylistItem>,
    onPick: (playlistId: Long) -> Unit,
    onCreate: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn {
            item { NewPlaylistRow(onClick = { creating = true }) }
            items(playlists, key = { it.id }) { playlist ->
                PlaylistRow(
                    playlist,
                    onClick = {
                        onPick(playlist.id)
                        onDismiss()
                    },
                )
            }
        }
    }
    if (creating) {
        PlaylistNameDialog(
            title = R.string.new_playlist,
            initialName = "",
            confirm = R.string.create,
            onConfirm = {
                onCreate(it)
                onDismiss()
            },
            onDismiss = { creating = false },
        )
    }
}
