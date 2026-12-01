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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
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
import app.rly3h.mirelia.library.AlbumSortField
import app.rly3h.mirelia.library.SortOrder
import app.rly3h.mirelia.ui.components.ArtworkThumb
import app.rly3h.mirelia.ui.components.EmptyMessage
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.components.PlayShuffleButtons
import app.rly3h.mirelia.ui.components.QueryEffect
import app.rly3h.mirelia.ui.components.SortAction
import app.rly3h.mirelia.ui.components.TabScaffold
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.components.playAll
import app.rly3h.mirelia.ui.nav.Albums
import kotlinx.coroutines.launch

class AlbumsActions(
    val onOpenAlbum: (albumKey: String) -> Unit,
    val onOpenSettings: () -> Unit,
    val onQueryChange: (String) -> Unit = {},
    val onSortChange: (SortOrder<AlbumSortField>) -> Unit = {},
    /** Plays every track of the listed albums. */
    val onPlayListed: (shuffle: Boolean) -> Unit = {},
)

private val SORT_FIELDS = listOf(
    AlbumSortField.TITLE to R.string.sort_title,
    AlbumSortField.ARTIST to R.string.sort_artist,
    AlbumSortField.YEAR to R.string.sort_year,
)

/** Binds [AlbumsScreen] to its ViewModel, which lives as long as the Albums back stack entry. */
@Composable
fun AlbumsRoute(onOpenAlbum: (albumKey: String) -> Unit, onPlay: PlayPaths, onOpenSettings: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<AlbumsViewModel>(
        factory = viewModelFactory {
            initializer {
                AlbumsViewModel(graph.libraryRepository, graph.settingsStore.albumSort, graph.settingsStore::setAlbumSort)
            }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    AlbumsScreen(
        state,
        AlbumsActions(
            onOpenAlbum,
            onOpenSettings,
            onQueryChange = viewModel::setQuery,
            onSortChange = viewModel::setSort,
            onPlayListed = { shuffle -> scope.launch { onPlay.playAll(viewModel.listedPaths(), shuffle) } },
        ),
    )
}

/** While a search lists some albums, Play and Shuffle above them queue all their tracks. */
@Composable
fun AlbumsScreen(state: AlbumsState, actions: AlbumsActions) {
    val search = rememberTextFieldState()
    QueryEffect(search, actions.onQueryChange)
    TabScaffold(
        R.string.tab_albums,
        Albums,
        actions.onOpenSettings,
        search = search,
        actions = { SortAction(SORT_FIELDS, state.sort, actions.onSortChange) },
    ) { padding ->
        val albums = state.albums
        when {
            albums == null -> Unit
            albums.isEmpty() -> EmptyMessage(
                if (search.text.isBlank()) R.string.no_albums else R.string.no_results,
                Modifier.padding(padding).fillMaxSize(),
            )
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (search.text.isNotBlank()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        PlayShuffleButtons(true, actions.onPlayListed, contentPadding = PaddingValues(0.dp))
                    }
                }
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
