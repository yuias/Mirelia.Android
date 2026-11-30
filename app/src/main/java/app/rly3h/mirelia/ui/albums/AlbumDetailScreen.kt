package app.rly3h.mirelia.ui.albums

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.ui.components.ArtworkThumb
import app.rly3h.mirelia.ui.components.DetailScaffold
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.components.PlayShuffleButtons
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.AlbumDetail

class AlbumDetailActions(
    val onPlay: PlayPaths,
    val onBack: () -> Unit,
)

/** Binds [AlbumDetailScreen] to a ViewModel that lives as long as this back stack entry. */
@Composable
fun AlbumDetailRoute(key: AlbumDetail, onPlay: PlayPaths, onBack: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<AlbumDetailViewModel>(
        factory = viewModelFactory { initializer { AlbumDetailViewModel(key.albumKey, graph.libraryRepository) } },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    AlbumDetailScreen(key, state, AlbumDetailActions(onPlay, onBack))
}

@Composable
fun AlbumDetailScreen(key: AlbumDetail, state: AlbumDetailState, actions: AlbumDetailActions) {
    DetailScaffold(key, actions.onBack) { padding ->
        val tracks = state.tracks
        val paths = remember(tracks) { tracks.orEmpty().map { it.path } }
        LazyColumn(Modifier.padding(padding)) {
            // An album that is gone (rescanned under another key) leaves only the back button.
            val album = state.album
            if (tracks == null || album == null) return@LazyColumn
            item {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ArtworkThumb(
                        album.artworkPath,
                        Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f),
                        cornerRadius = 24.dp,
                        placeholder = R.drawable.ic_album,
                    )
                    Text(
                        album.title ?: stringResource(R.string.unknown_album),
                        Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                    val artist = album.artist ?: stringResource(R.string.unknown_artist)
                    Text(
                        listOfNotNull(artist, state.year?.toString()).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item { PlayShuffleButtons(paths, actions.onPlay) }
            itemsIndexed(tracks, key = { _, track -> track.path }) { index, track ->
                ListItem(
                    headlineContent = { Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = {
                        Box(Modifier.widthIn(min = 32.dp), contentAlignment = Alignment.Center) {
                            Text(
                                track.trackNumber?.toString().orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    modifier = Modifier.clickable { actions.onPlay(paths, index, false) },
                )
            }
        }
    }
}
