package app.rly3h.mirelia.ui.artists

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.ui.albums.AlbumCard
import app.rly3h.mirelia.ui.components.DetailScaffold
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.components.PlayShuffleButtons
import app.rly3h.mirelia.ui.components.SongListItem
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.ArtistDetail

class ArtistDetailActions(
    val onPlay: PlayPaths,
    val onOpenAlbum: (albumKey: String) -> Unit,
    val onBack: () -> Unit,
)

/** Binds [ArtistDetailScreen] to a ViewModel that lives as long as this back stack entry. */
@Composable
fun ArtistDetailRoute(key: ArtistDetail, onPlay: PlayPaths, onOpenAlbum: (albumKey: String) -> Unit, onBack: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<ArtistDetailViewModel>(
        factory = viewModelFactory { initializer { ArtistDetailViewModel(key.artistKey, graph.libraryRepository) } },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    ArtistDetailScreen(key, state, ArtistDetailActions(onPlay, onOpenAlbum, onBack))
}

@Composable
fun ArtistDetailScreen(key: ArtistDetail, state: ArtistDetailState, actions: ArtistDetailActions) {
    DetailScaffold(key, actions.onBack) { padding ->
        val albums = state.albums
        val songs = state.songs
        val paths = remember(songs) { songs.orEmpty().map { it.path } }
        LazyColumn(Modifier.padding(padding)) {
            // An artist that is gone (rescanned under another key) leaves only the back button.
            val artist = state.artist
            if (artist == null || albums == null || songs == null) return@LazyColumn
            item {
                Text(
                    artist.name ?: stringResource(R.string.unknown_artist),
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.headlineMedium,
                )
            }
            item { PlayShuffleButtons(paths, actions.onPlay) }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(albums, key = { it.albumKey }) { album ->
                        AlbumCard(album, onClick = { actions.onOpenAlbum(album.albumKey) }, modifier = Modifier.width(140.dp))
                    }
                }
            }
            itemsIndexed(songs, key = { _, song -> song.path }) { index, song ->
                SongListItem(song, onClick = { actions.onPlay(paths, index, false) })
            }
        }
    }
}
