package app.rly3h.mirelia.ui.songs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.SongItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** [songs] is null until the library has been read once, so an empty library is not shown meanwhile. */
data class SongsState(val songs: List<SongItem>? = null, val refreshing: Boolean = false)

/** [scan] runs a forced library scan; it is called when the user pulls to refresh. */
class SongsViewModel(repository: LibraryRepository, private val scan: suspend () -> Unit) : ViewModel() {
    private val refreshing = MutableStateFlow(false)

    val state: StateFlow<SongsState> = combine(repository.songs, refreshing, ::SongsState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SongsState())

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
