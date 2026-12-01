package app.rly3h.mirelia.ui.artists

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.ArtistSortField
import app.rly3h.mirelia.library.SortOrder
import app.rly3h.mirelia.ui.components.EmptyMessage
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.components.PlayShuffleButtons
import app.rly3h.mirelia.ui.components.QueryEffect
import app.rly3h.mirelia.ui.components.SortAction
import app.rly3h.mirelia.ui.components.TabScaffold
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.components.playAll
import app.rly3h.mirelia.ui.nav.Artists
import kotlinx.coroutines.launch

class ArtistsActions(
    val onOpenArtist: (artistKey: String) -> Unit,
    val onOpenSettings: () -> Unit,
    val onQueryChange: (String) -> Unit = {},
    val onSortChange: (SortOrder<ArtistSortField>) -> Unit = {},
    /** Plays every track of the listed artists. */
    val onPlayListed: (shuffle: Boolean) -> Unit = {},
)

/** Binds [ArtistsScreen] to its ViewModel, which lives as long as the Artists back stack entry. */
@Composable
fun ArtistsRoute(onOpenArtist: (artistKey: String) -> Unit, onPlay: PlayPaths, onOpenSettings: () -> Unit) {
    val graph = appGraph()
    val viewModel = viewModel<ArtistsViewModel>(
        factory = viewModelFactory {
            initializer {
                ArtistsViewModel(graph.libraryRepository, graph.settingsStore.artistSort, graph.settingsStore::setArtistSort)
            }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    ArtistsScreen(
        state,
        ArtistsActions(
            onOpenArtist,
            onOpenSettings,
            onQueryChange = viewModel::setQuery,
            onSortChange = viewModel::setSort,
            onPlayListed = { shuffle -> scope.launch { onPlay.playAll(viewModel.listedPaths(), shuffle) } },
        ),
    )
}

/** While a search lists some artists, Play and Shuffle above them queue all their tracks. */
@Composable
fun ArtistsScreen(state: ArtistsState, actions: ArtistsActions) {
    val search = rememberTextFieldState()
    QueryEffect(search, actions.onQueryChange)
    TabScaffold(
        R.string.tab_artists,
        Artists,
        actions.onOpenSettings,
        search = search,
        // Artists sort by name only, so the menu offers just the direction.
        actions = { SortAction(emptyList(), state.sort, actions.onSortChange) },
    ) { padding ->
        val artists = state.artists
        when {
            artists == null -> Unit
            artists.isEmpty() -> EmptyMessage(
                if (search.text.isBlank()) R.string.no_artists else R.string.no_results,
                Modifier.padding(padding).fillMaxSize(),
            )
            else -> LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                if (search.text.isNotBlank()) {
                    item { PlayShuffleButtons(true, actions.onPlayListed) }
                }
                items(artists, key = { it.artistKey }) { artist ->
                    ListItem(
                        headlineContent = {
                            Text(
                                artist.name ?: stringResource(R.string.unknown_artist),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = {
                            Text(
                                pluralStringResource(R.plurals.album_count, artist.albumCount, artist.albumCount) +
                                    " · " +
                                    pluralStringResource(R.plurals.song_count, artist.trackCount, artist.trackCount),
                            )
                        },
                        leadingContent = { ArtistAvatar(artist.name) },
                        modifier = Modifier.clickable { actions.onOpenArtist(artist.artistKey) },
                    )
                }
            }
        }
    }
}

/** A circle with the artist's initial, or a person icon when the name is unknown. */
@Composable
private fun ArtistAvatar(name: String?) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (name == null) {
            Icon(painterResource(R.drawable.ic_person), null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        } else {
            val initial = name.trimStart().let { String(Character.toChars(it.codePointAt(0))) }.uppercase()
            Text(initial, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}
