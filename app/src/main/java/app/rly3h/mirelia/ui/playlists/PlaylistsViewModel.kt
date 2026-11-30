package app.rly3h.mirelia.ui.playlists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.playlist.PlaylistItem
import app.rly3h.mirelia.playlist.PlaylistRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** [playlists] is null until they have been read once. */
data class PlaylistsState(val playlists: List<PlaylistItem>? = null)

/** The playlist list, and the edits the Playlists tab and the add-to-playlist sheet make. */
class PlaylistsViewModel(private val repository: PlaylistRepository) : ViewModel() {
    val state: StateFlow<PlaylistsState> = repository.playlists
        .map(::PlaylistsState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), PlaylistsState())

    fun create(name: String, trackIds: List<Long> = emptyList()) {
        viewModelScope.launch { repository.create(name, trackIds) }
    }

    fun addTracks(playlistId: Long, trackIds: List<Long>) {
        viewModelScope.launch { repository.addTracks(playlistId, trackIds) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/**
 * One playlist's header and its tracks. [playlist] is null while unread and after the playlist is
 * deleted; [tracks] is null until read.
 */
data class PlaylistDetailState(val playlist: PlaylistItem? = null, val tracks: List<SongItem>? = null)

class PlaylistDetailViewModel(private val id: Long, private val repository: PlaylistRepository) : ViewModel() {
    val state: StateFlow<PlaylistDetailState> = combine(repository.playlist(id), repository.tracks(id), ::PlaylistDetailState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), PlaylistDetailState())

    fun rename(name: String) {
        viewModelScope.launch { repository.rename(id, name) }
    }

    /** Deletes the playlist, then calls [onDeleted]; the screen closes only once the delete is done. */
    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            repository.delete(id)
            onDeleted()
        }
    }

    fun removeAt(index: Int) {
        viewModelScope.launch { repository.removeAt(id, index) }
    }

    fun move(from: Int, to: Int) {
        viewModelScope.launch { repository.move(id, from, to) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
