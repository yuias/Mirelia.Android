package app.rly3h.mirelia.ui.songs

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.ui.components.EmptyMessage
import app.rly3h.mirelia.ui.components.MenuAction
import app.rly3h.mirelia.ui.components.OverflowMenu
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.components.PlayShuffleButtons
import app.rly3h.mirelia.ui.components.SongListItem
import app.rly3h.mirelia.ui.components.TabScaffold
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.Songs
import app.rly3h.mirelia.ui.playlists.AddToPlaylistSheet
import app.rly3h.mirelia.ui.playlists.AddToPlaylistSlot

class SongsActions(
    val onPlay: PlayPaths,
    val onRefresh: () -> Unit,
    val onOpenSettings: () -> Unit,
    val addToPlaylist: AddToPlaylistSlot = { trackIds, onDismiss -> AddToPlaylistSheet(trackIds, onDismiss) },
)

/** Binds [SongsScreen] to its ViewModel, which lives as long as the Songs back stack entry. */
@Composable
fun SongsRoute(onPlay: PlayPaths, onOpenSettings: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<SongsViewModel>(
        factory = viewModelFactory {
            initializer { SongsViewModel(graph.libraryRepository) { graph.libraryScanner.scan(force = true) } }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    SongsScreen(state, SongsActions(onPlay, viewModel::refresh, onOpenSettings))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongsScreen(state: SongsState, actions: SongsActions) {
    var sheetTrackIds by remember { mutableStateOf<List<Long>?>(null) }
    TabScaffold(R.string.tab_songs, Songs, actions.onOpenSettings) { padding ->
        // Even an empty list is scrollable, so it can be pulled to refresh.
        PullToRefreshBox(state.refreshing, actions.onRefresh, Modifier.padding(padding).fillMaxSize()) {
            val songs = state.songs
            val paths = remember(songs) { songs.orEmpty().map { it.path } }
            LazyColumn(Modifier.fillMaxSize()) {
                when {
                    songs == null -> Unit
                    songs.isEmpty() -> item { EmptyMessage(R.string.no_songs, Modifier.fillParentMaxSize()) }
                    else -> {
                        item { PlayShuffleButtons(paths, actions.onPlay) }
                        itemsIndexed(songs, key = { _, song -> song.path }) { index, song ->
                            SongListItem(
                                song,
                                onClick = { actions.onPlay(paths, index, false) },
                                trailing = {
                                    OverflowMenu(
                                        listOf(MenuAction(R.string.add_to_playlist) { sheetTrackIds = listOf(song.id) }),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    sheetTrackIds?.let { ids -> actions.addToPlaylist(ids) { sheetTrackIds = null } }
}
