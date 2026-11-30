package app.rly3h.mirelia.ui.albums

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.AlbumItem
import app.rly3h.mirelia.ui.components.ArtworkThumb
import app.rly3h.mirelia.ui.components.EmptyMessage
import app.rly3h.mirelia.ui.components.TabScaffold
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.Albums

class AlbumsActions(
    val onOpenAlbum: (albumKey: String) -> Unit,
    val onOpenSettings: () -> Unit,
)

/** Binds [AlbumsScreen] to its ViewModel, which lives as long as the Albums back stack entry. */
@Composable
fun AlbumsRoute(onOpenAlbum: (albumKey: String) -> Unit, onOpenSettings: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<AlbumsViewModel>(
        factory = viewModelFactory { initializer { AlbumsViewModel(graph.libraryRepository) } },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    AlbumsScreen(state, AlbumsActions(onOpenAlbum, onOpenSettings))
}

@Composable
fun AlbumsScreen(state: AlbumsState, actions: AlbumsActions) {
    TabScaffold(R.string.tab_albums, Albums, actions.onOpenSettings) { padding ->
        val albums = state.albums
        when {
            albums == null -> Unit
            albums.isEmpty() -> EmptyMessage(R.string.no_albums, Modifier.padding(padding).fillMaxSize())
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(albums, key = { it.albumKey }) { album ->
                    AlbumCard(album, onClick = { actions.onOpenAlbum(album.albumKey) })
                }
            }
        }
    }
}

/** An album's rounded artwork over its title and artist. The width comes from [modifier]. */
@Composable
fun AlbumCard(album: AlbumItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clickable(onClick = onClick)) {
        ArtworkThumb(
            album.artworkPath,
            Modifier.fillMaxWidth().aspectRatio(1f),
            cornerRadius = 16.dp,
            placeholder = R.drawable.ic_album,
        )
        Text(
            album.title ?: stringResource(R.string.unknown_album),
            Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            album.artist ?: stringResource(R.string.unknown_artist),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
