package app.rly3h.mirelia.ui.albums

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.library.AlbumItem
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.SongItem
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** [albums] is null until the library has been read once. */
data class AlbumsState(val albums: List<AlbumItem>? = null)

class AlbumsViewModel(repository: LibraryRepository) : ViewModel() {
    // The database lists untitled albums first; they go last, where they are least in the way.
    val state: StateFlow<AlbumsState> = repository.albums
        .map { albums -> AlbumsState(albums.sortedBy { it.title == null }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AlbumsState())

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
