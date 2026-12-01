package app.rly3h.mirelia.ui.artists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.library.AlbumItem
import app.rly3h.mirelia.library.ArtistItem
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.ArtistSortField
import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.library.SortOrder
import app.rly3h.mirelia.library.TextNormalizer
import app.rly3h.mirelia.library.sortedByKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** [artists] is null until the library has been read once. Otherwise it holds the artists that match the query, in [sort] order. */
data class ArtistsState(
    val artists: List<ArtistItem>? = null,
    val sort: SortOrder<ArtistSortField> = SortOrder(ArtistSortField.NAME),
)

/** [sort] is the stored sort order, and [saveSort] stores a new one. */
class ArtistsViewModel(
    private val repository: LibraryRepository,
    sort: Flow<SortOrder<ArtistSortField>> = flowOf(SortOrder(ArtistSortField.NAME)),
    private val saveSort: suspend (SortOrder<ArtistSortField>) -> Unit = {},
) : ViewModel() {
    private class Entry(val artist: ArtistItem, val nameKey: String?, val searchFields: List<String>)

    private val query = MutableStateFlow("")

    // Tracks without an artist form one group with no name, which has no key and so goes last.
    private val entries = repository.artists.map { artists ->
        artists.map { Entry(it, it.name?.let(TextNormalizer::sortKey), listOf(TextNormalizer.normalizeSearch(it.name))) }
    }

    val state: StateFlow<ArtistsState> = combine(entries, query, sort) { entries, query, sort ->
        val terms = TextNormalizer.searchTerms(query)
        val artists = entries.filter { TextNormalizer.matches(terms, it.searchFields) }
            .sortedByKey(sort.descending) { it.nameKey }
            .map { it.artist }
        ArtistsState(artists, sort)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ArtistsState())

    fun setQuery(text: String) {
        query.value = text
    }

    fun setSort(order: SortOrder<ArtistSortField>) {
        viewModelScope.launch { saveSort(order) }
    }

    /** The paths of every track of the listed artists, in list order. */
    suspend fun listedPaths(): List<String> =
        repository.tracksOfArtists(state.value.artists.orEmpty().map { it.artistKey }).map { it.path }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/**
 * One artist's albums and all songs. All three are null until read, and [artist] stays null
 * when the artist is not in the library (any more).
 */
data class ArtistDetailState(
    val artist: ArtistItem? = null,
    val albums: List<AlbumItem>? = null,
    val songs: List<SongItem>? = null,
)

class ArtistDetailViewModel(artistKey: String, repository: LibraryRepository) : ViewModel() {
    val state: StateFlow<ArtistDetailState> = combine(
        repository.artists,
        repository.artistAlbums(artistKey),
        repository.artistTracks(artistKey),
    ) { artists, albums, songs ->
        ArtistDetailState(artists.firstOrNull { it.artistKey == artistKey }, albums, songs)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ArtistDetailState())

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
