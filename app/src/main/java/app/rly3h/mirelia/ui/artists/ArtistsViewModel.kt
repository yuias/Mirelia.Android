package app.rly3h.mirelia.ui.artists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.library.AlbumItem
import app.rly3h.mirelia.library.ArtistItem
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.SongItem
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** [artists] is null until the library has been read once. */
data class ArtistsState(val artists: List<ArtistItem>? = null)

class ArtistsViewModel(repository: LibraryRepository) : ViewModel() {
    // Tracks without an artist form one group with no name. The database lists it first; it goes last.
    val state: StateFlow<ArtistsState> = repository.artists
        .map { artists -> ArtistsState(artists.sortedBy { it.name == null }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ArtistsState())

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
