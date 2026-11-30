package app.rly3h.mirelia.ui.playlists

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.NavKey
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playlist.UnresolvedEntry
import app.rly3h.mirelia.ui.components.ArtworkThumb
import app.rly3h.mirelia.ui.components.DetailScaffold
import app.rly3h.mirelia.ui.components.EmptyMessage
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.components.PlayShuffleButtons
import app.rly3h.mirelia.ui.components.SongListItem
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.LinkedPlaylist
import app.rly3h.mirelia.ui.nav.PlaylistDetail

/** [onOpenChild] takes the URI of a file in a linked folder; [onOpenPlaylist] the id of an internal playlist. */
class LinkedPlaylistActions(
    val onPlay: PlayPaths,
    val onBack: () -> Unit,
    val onOpenChild: (uri: String) -> Unit,
    val onImport: () -> Unit,
    val onDismissImported: () -> Unit,
    val onOpenPlaylist: (playlistId: Long) -> Unit,
    val onRemove: () -> Unit,
)

/** Binds [LinkedPlaylistScreen] to a ViewModel that lives as long as this back stack entry. */
@Composable
fun LinkedPlaylistRoute(key: LinkedPlaylist, onPlay: PlayPaths, onOpen: (NavKey) -> Unit, onBack: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<LinkedPlaylistViewModel>(
        factory = viewModelFactory {
            initializer { LinkedPlaylistViewModel(key.sourceId, key.childUri, graph.m3uSources) }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The file is read again every time the screen is opened, so edits made elsewhere show up.
    LaunchedEffect(Unit) { viewModel.load() }
    LinkedPlaylistScreen(
        key,
        state,
        LinkedPlaylistActions(
            onPlay = onPlay,
            onBack = onBack,
            onOpenChild = { onOpen(LinkedPlaylist(key.sourceId, it)) },
            onImport = {
                // Without unresolved entries there is nothing to show, so go straight to the playlist.
                viewModel.import { if (it.unresolved.isEmpty()) onOpen(PlaylistDetail(it.playlistId)) }
            },
            onDismissImported = viewModel::dismissImported,
            onOpenPlaylist = { onOpen(PlaylistDetail(it)) },
            onRemove = { viewModel.remove(onRemoved = onBack) },
        ),
    )
}

@Composable
fun LinkedPlaylistScreen(key: LinkedPlaylist, state: LinkedPlaylistState, actions: LinkedPlaylistActions) {
    var showUnresolved by rememberSaveable { mutableStateOf(false) }
    DetailScaffold(key, actions.onBack) { padding ->
        when (val content = state.content) {
            LinkedContent.Loading -> Unit
            is LinkedContent.Unavailable -> Column(
                Modifier.padding(padding).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.unavailable),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (content.removable) {
                    Button(onClick = actions.onRemove) { Text(stringResource(R.string.remove_link)) }
                }
            }
            is LinkedContent.Folder -> if (content.children.isEmpty()) {
                EmptyMessage(R.string.no_playlist_files, Modifier.padding(padding).fillMaxSize())
            } else {
                LazyColumn(Modifier.padding(padding)) {
                    item { Title(content.title) }
                    items(content.children, key = { it.uri }) { child ->
                        ListItem(
                            headlineContent = { Text(child.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = {
                                ArtworkThumb(null, Modifier.size(48.dp), placeholder = R.drawable.ic_description)
                            },
                            modifier = Modifier.clickable { actions.onOpenChild(child.uri) },
                        )
                    }
                }
            }
            is LinkedContent.Playlist -> {
                val paths = remember(content.tracks) { content.tracks.map { it.path } }
                LazyColumn(Modifier.padding(padding)) {
                    item { Title(content.title, pluralStringResource(R.plurals.song_count, paths.size, paths.size)) }
                    if (content.unresolved.isNotEmpty()) {
                        item {
                            AssistChip(
                                onClick = { showUnresolved = true },
                                label = {
                                    val count = content.unresolved.size
                                    Text(pluralStringResource(R.plurals.unresolved_count, count, count))
                                },
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }
                    item { PlayShuffleButtons(paths, actions.onPlay) }
                    item {
                        OutlinedButton(
                            onClick = actions.onImport,
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            enabled = paths.isNotEmpty(),
                        ) { Text(stringResource(R.string.import_as_playlist)) }
                    }
                    // The same track can be listed twice, so rows are told apart by their index.
                    itemsIndexed(content.tracks) { index, track ->
                        SongListItem(track, onClick = { actions.onPlay(paths, index, false) })
                    }
                }
                if (showUnresolved) {
                    UnresolvedDialog(content.unresolved, confirm = null, onDismiss = { showUnresolved = false })
                }
            }
        }
    }
    val imported = state.imported
    if (imported != null && imported.unresolved.isNotEmpty()) {
        UnresolvedDialog(
            imported.unresolved,
            confirm = R.string.open_playlist to { actions.onOpenPlaylist(imported.playlistId) },
            onDismiss = actions.onDismissImported,
        )
    }
}

@Composable
private fun Title(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The entries that matched no track. [confirm] is an extra action that also closes the dialog. */
@Composable
private fun UnresolvedDialog(
    unresolved: List<UnresolvedEntry>,
    confirm: Pair<Int, () -> Unit>?,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.unresolved_count, unresolved.size, unresolved.size)) },
        text = {
            LazyColumn {
                items(unresolved) { entry ->
                    ListItem(
                        headlineContent = { Text(entry.raw, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(stringResource(R.string.line_number, entry.lineNumber)) },
                    )
                }
            }
        },
        confirmButton = {
            if (confirm != null) {
                TextButton(
                    onClick = {
                        onDismiss()
                        confirm.second()
                    },
                ) { Text(stringResource(confirm.first)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
