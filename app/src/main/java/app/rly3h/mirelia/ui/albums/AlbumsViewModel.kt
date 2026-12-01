package app.rly3h.mirelia.ui.albums

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.library.AlbumItem
import app.rly3h.mirelia.library.AlbumSortField
import app.rly3h.mirelia.library.LibraryRepository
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

/** [albums] is null until the library has been read once. Otherwise it holds the albums that match the query, in [sort] order. */
data class AlbumsState(
    val albums: List<AlbumItem>? = null,
    val sort: SortOrder<AlbumSortField> = SortOrder(AlbumSortField.TITLE),
)

/** [sort] is the stored sort order, and [saveSort] stores a new one. */
class AlbumsViewModel(
    private val repository: LibraryRepository,
    sort: Flow<SortOrder<AlbumSortField>> = flowOf(SortOrder(AlbumSortField.TITLE)),
    private val saveSort: suspend (SortOrder<AlbumSortField>) -> Unit = {},
) : ViewModel() {
    private class Entry(val album: AlbumItem, val titleKey: String?, val artistKey: String?, val searchFields: List<String>)

    private val query = MutableStateFlow("")

    // Untitled albums and albums without an artist have no key there, so they go last.
    private val entries = repository.albums.map { albums ->
        albums.map {
            Entry(
                it,
                it.title?.let(TextNormalizer::sortKey),
                it.artist?.let(TextNormalizer::sortKey),
                listOf(it.title, it.artist).map(TextNormalizer::normalizeSearch),
            )
        }
    }

    val state: StateFlow<AlbumsState> = combine(entries, query, sort) { entries, query, sort ->
        val terms = TextNormalizer.searchTerms(query)
        val byTitle = entries.filter { TextNormalizer.matches(terms, it.searchFields) }
            .sortedByKey(descending = sort.field == AlbumSortField.TITLE && sort.descending) { it.titleKey }
        // Albums with the same artist or year stay in title order.
        val sorted = when (sort.field) {
            AlbumSortField.TITLE -> byTitle
            AlbumSortField.ARTIST -> byTitle.sortedByKey(sort.descending) { it.artistKey }
            AlbumSortField.YEAR -> byTitle.sortedByKey(sort.descending) { it.album.year }
        }
        AlbumsState(sorted.map { it.album }, sort)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AlbumsState())

    fun setQuery(text: String) {
        query.value = text
    }

    fun setSort(order: SortOrder<AlbumSortField>) {
        viewModelScope.launch { saveSort(order) }
    }

    /** The paths of every track of the listed albums, in list order. */
    suspend fun listedPaths(): List<String> =
        repository.tracksOfAlbums(state.value.albums.orEmpty().map { it.albumKey }).map { it.path }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/**
 * One album's header and its tracks. [tracks] is null until read; [album] is null when the
 * album is not in the library (any more). [year] is the earliest year among the tracks.
 */
data class AlbumDetailState(
    val album: AlbumItem? = null,
    val year: Int? = null,
    val tracks: List<SongItem>? = null,
)

class AlbumDetailViewModel(albumKey: String, repository: LibraryRepository) : ViewModel() {
    // The tracks arrive already ordered by disc, track number, then title.
    val state: StateFlow<AlbumDetailState> = combine(repository.albumTracks(albumKey), repository.albums) { tracks, albums ->
        AlbumDetailState(
            album = albums.firstOrNull { it.albumKey == albumKey },
            year = tracks.mapNotNull { it.year }.minOrNull(),
            tracks = tracks,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AlbumDetailState())

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
