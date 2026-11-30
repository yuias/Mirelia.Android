package app.rly3h.mirelia.ui.playlists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.playlist.DocumentChild
import app.rly3h.mirelia.playlist.LinkedSource
import app.rly3h.mirelia.playlist.M3uImport
import app.rly3h.mirelia.playlist.M3uSources
import app.rly3h.mirelia.playlist.PlaylistItem
import app.rly3h.mirelia.playlist.PlaylistRepository
import app.rly3h.mirelia.playlist.UnresolvedEntry
import app.rly3h.mirelia.playlist.playlistNameOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [playlists] is null until they have been read once. [linked] are the linked files and folders. */
data class PlaylistsState(val playlists: List<PlaylistItem>? = null, val linked: List<LinkedSource> = emptyList())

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

/** The linked files and folders of the Playlists tab. */
class LinkedSourcesViewModel(private val sources: M3uSources) : ViewModel() {
    private val refreshes = MutableStateFlow(0)

    /**
     * Every source with its availability. It is checked again on [refresh] and when the links
     * change. The rows come first, taken as available, and each row is replaced as its check
     * finishes, so a slow provider does not hold back the list.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val linked: StateFlow<List<LinkedSource>> = combine(sources.sources, refreshes) { list, _ -> list }
        .transformLatest { list ->
            val rows = list.map { LinkedSource(it.id, it.uri, it.isTree, it.displayName, available = true) }.toMutableList()
            emit(rows.toList())
            list.forEachIndexed { index, source ->
                rows[index] = sources.inspect(source)
                emit(rows.toList())
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    /** Reads folders and checks files again, for when the screen is opened. */
    fun refresh() = refreshes.update { it + 1 }

    fun add(uri: String, isTree: Boolean) {
        viewModelScope.launch { sources.add(uri, isTree) }
    }

    fun remove(id: Long) {
        viewModelScope.launch { sources.remove(id) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/** What a linked destination shows. */
sealed interface LinkedContent {
    data object Loading : LinkedContent

    /** The file or folder cannot be reached. [removable] is true for a linked source itself, not for a file in a folder. */
    data class Unavailable(val removable: Boolean) : LinkedContent

    /** The playlist files of a linked folder. */
    data class Folder(val title: String, val children: List<DocumentChild>) : LinkedContent

    /** A playlist file read just now, [title] being its name without the extension: [tracks] are the entries found in the library, [unresolved] the others. */
    data class Playlist(val title: String, val tracks: List<SongItem>, val unresolved: List<UnresolvedEntry>) : LinkedContent
}

/** [imported] is the outcome of the last import, until it is dismissed. */
data class LinkedPlaylistState(val content: LinkedContent = LinkedContent.Loading, val imported: M3uImport? = null)

/**
 * One linked destination: a linked file, a linked folder, or a file in a linked folder when
 * [childUri] is set. [load] reads it again every time.
 */
class LinkedPlaylistViewModel(
    private val sourceId: Long,
    private val childUri: String?,
    private val sources: M3uSources,
) : ViewModel() {
    private val _state = MutableStateFlow(LinkedPlaylistState())
    val state: StateFlow<LinkedPlaylistState> = _state

    // The file the open playlist was read from; set by load.
    private var playlistUri: String? = null
    private var importing = false

    fun load() {
        viewModelScope.launch {
            val source = sources.source(sourceId)
            val content = when {
                source == null -> LinkedContent.Unavailable(removable = false)
                source.isTree && childUri == null -> {
                    val inspected = sources.inspect(source)
                    if (inspected.available) {
                        LinkedContent.Folder(source.displayName, inspected.children)
                    } else {
                        LinkedContent.Unavailable(removable = true)
                    }
                }
                else -> {
                    val uri = childUri ?: source.uri
                    playlistUri = uri
                    val resolution = sources.resolve(uri)
                    if (resolution == null) {
                        LinkedContent.Unavailable(removable = childUri == null)
                    } else {
                        val fileName = if (childUri == null) source.displayName else sources.displayName(uri) ?: source.displayName
                        LinkedContent.Playlist(playlistNameOf(fileName), sources.songs(resolution.resolved), resolution.unresolved)
                    }
                }
            }
            _state.update { it.copy(content = content) }
        }
    }

    /** Imports the open playlist, then calls [onImported]. Ignored while an import is running or when no playlist is open. */
    fun import(onImported: (M3uImport) -> Unit) {
        val playlist = _state.value.content as? LinkedContent.Playlist ?: return
        val uri = playlistUri ?: return
        if (importing) return
        importing = true
        viewModelScope.launch {
            try {
                val result = sources.import(uri, playlist.title) ?: return@launch
                _state.update { it.copy(imported = result) }
                onImported(result)
            } finally {
                importing = false
            }
        }
    }

    fun dismissImported() = _state.update { it.copy(imported = null) }

    /** Unlinks the source, then calls [onRemoved]. */
    fun remove(onRemoved: () -> Unit) {
        viewModelScope.launch {
            sources.remove(sourceId)
            onRemoved()
        }
    }
}
