package app.rly3h.mirelia.ui.playlists

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.playlist.LinkedSource
import app.rly3h.mirelia.playlist.PlaylistItem
import app.rly3h.mirelia.ui.components.ArtworkThumb
import app.rly3h.mirelia.ui.components.MenuAction
import app.rly3h.mirelia.ui.components.OverflowMenu
import app.rly3h.mirelia.ui.components.TabScaffold
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.Playlists

class PlaylistsActions(
    val onOpen: (playlistId: Long) -> Unit,
    val onCreate: (name: String) -> Unit,
    val onOpenSettings: () -> Unit,
    val onLinkFile: () -> Unit = {},
    val onLinkFolder: () -> Unit = {},
    val onOpenLinked: (sourceId: Long) -> Unit = {},
    val onRemoveLinked: (sourceId: Long) -> Unit = {},
)

// Players and exporters label m3u files with any of these, or with none; "*/*" lets the user pick the rest.
private val PLAYLIST_MIME_TYPES = arrayOf(
    "audio/x-mpegurl",
    "audio/mpegurl",
    "application/vnd.apple.mpegurl",
    "application/x-mpegurl",
    "*/*",
)

/** Binds [PlaylistsScreen] to its ViewModels, which live as long as the Playlists back stack entry. */
@Composable
fun PlaylistsRoute(onOpenPlaylist: (Long) -> Unit, onOpenLinked: (Long) -> Unit, onOpenSettings: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<PlaylistsViewModel>(
        factory = viewModelFactory { initializer { PlaylistsViewModel(graph.playlistRepository) } },
    )
    val linkedViewModel = viewModel<LinkedSourcesViewModel>(
        factory = viewModelFactory { initializer { LinkedSourcesViewModel(graph.m3uSources) } },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val linked by linkedViewModel.linked.collectAsStateWithLifecycle()
    // Folders are listed and files checked every time the screen is opened.
    LaunchedEffect(Unit) { linkedViewModel.refresh() }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) linkedViewModel.add(uri.toString(), isTree = false)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) linkedViewModel.add(uri.toString(), isTree = true)
    }
    PlaylistsScreen(
        state.copy(linked = linked),
        PlaylistsActions(
            onOpen = onOpenPlaylist,
            onCreate = { viewModel.create(it) },
            onOpenSettings = onOpenSettings,
            onLinkFile = { pickFile.launch(PLAYLIST_MIME_TYPES) },
            onLinkFolder = { pickFolder.launch(null) },
            onOpenLinked = onOpenLinked,
            onRemoveLinked = linkedViewModel::remove,
        ),
    )
}

/** The internal playlists, then the linked files and folders, above the rows that create or link one. */
@Composable
fun PlaylistsScreen(state: PlaylistsState, actions: PlaylistsActions) {
    var creating by rememberSaveable { mutableStateOf(false) }
    TabScaffold(R.string.tab_playlists, Playlists, actions.onOpenSettings) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            items(state.playlists.orEmpty(), key = { "playlist:${it.id}" }) { playlist ->
                PlaylistRow(playlist, onClick = { actions.onOpen(playlist.id) })
            }
            items(state.linked, key = { "linked:${it.id}" }) { source ->
                LinkedSourceRow(source, onClick = { actions.onOpenLinked(source.id) }, onRemove = { actions.onRemoveLinked(source.id) })
            }
            item { NewPlaylistRow(onClick = { creating = true }) }
            item { ActionRow(R.string.link_playlist_file, actions.onLinkFile) }
            item { ActionRow(R.string.link_playlist_folder, actions.onLinkFolder) }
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
private fun ActionRow(@StringRes label: Int, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        leadingContent = { ArtworkThumb(null, Modifier.size(48.dp), placeholder = R.drawable.ic_add) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun LinkedSourceRow(source: LinkedSource, onClick: () -> Unit, onRemove: () -> Unit) {
    ListItem(
        headlineContent = { Text(source.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (source.available) null else ({ Text(stringResource(R.string.unavailable)) }),
        leadingContent = {
            ArtworkThumb(
                null,
                Modifier.size(48.dp),
                placeholder = if (source.isTree) R.drawable.ic_folder else R.drawable.ic_description,
            )
        },
        trailingContent = { OverflowMenu(listOf(MenuAction(R.string.remove_link, onRemove))) },
        modifier = Modifier.clickable(onClick = onClick),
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
    // The cursor starts after the existing name, so a rename can append to it.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialName, TextRange(initialName.length)))
    }
    val name = field.text
    val valid = name.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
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
