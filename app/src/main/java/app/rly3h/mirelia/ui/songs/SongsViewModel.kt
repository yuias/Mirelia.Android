package app.rly3h.mirelia.ui.songs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.library.SongSortField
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

/**
 * [songs] is null until the library has been read once, so an empty library is not shown
 * meanwhile. Otherwise it holds the songs that match the query, in [sort] order.
 */
data class SongsState(
    val songs: List<SongItem>? = null,
    val refreshing: Boolean = false,
    val sort: SortOrder<SongSortField> = SortOrder(SongSortField.TITLE),
)

/**
 * [scan] runs a forced library scan; it is called when the user pulls to refresh. [sort] is the
 * stored sort order, and [saveSort] stores a new one.
 */
class SongsViewModel(
    repository: LibraryRepository,
    sort: Flow<SortOrder<SongSortField>> = flowOf(SortOrder(SongSortField.TITLE)),
    private val saveSort: suspend (SortOrder<SongSortField>) -> Unit = {},
    private val scan: suspend () -> Unit,
) : ViewModel() {
    private class Entry(val song: SongItem, val titleKey: String, val searchFields: List<String>)

    private val refreshing = MutableStateFlow(false)
    private val query = MutableStateFlow("")

    // Normalized once per library change, not on every keystroke.
    private val entries = repository.songs.map { songs ->
        songs.map { song ->
            Entry(
                song,
                TextNormalizer.sortKey(song.title),
                listOf(song.title, song.artist, song.album).map(TextNormalizer::normalizeSearch),
            )
        }
    }

    val state: StateFlow<SongsState> = combine(entries, query, sort, refreshing) { entries, query, sort, refreshing ->
        val terms = TextNormalizer.searchTerms(query)
        val matching = entries.filter { TextNormalizer.matches(terms, it.searchFields) }
        val sorted = when (sort.field) {
            SongSortField.TITLE -> matching.sortedByKey(sort.descending) { it.titleKey }
            SongSortField.YEAR -> matching.sortedByKey(descending = false) { it.titleKey }
                .sortedByKey(sort.descending) { it.song.year }
        }
        SongsState(sorted.map { it.song }, refreshing, sort)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SongsState())

    fun setQuery(text: String) {
        query.value = text
    }

    fun setSort(order: SortOrder<SongSortField>) {
        viewModelScope.launch { saveSort(order) }
    }

    fun refresh() {
        if (!refreshing.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                scan()
            } finally {
                refreshing.value = false
            }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
