package app.rly3h.mirelia.playlist

import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.library.db.PlaylistDao
import app.rly3h.mirelia.library.toSongItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** One internal playlist as a list row. */
data class PlaylistItem(val id: Long, val name: String, val trackCount: Int)

/**
 * The internal playlists. Every edit is one database transaction that rewrites the entry
 * positions. A track may occur in a playlist more than once. [now] supplies the time stamps.
 */
class PlaylistRepository(
    private val dao: PlaylistDao,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Every playlist ordered by name, with its entry count. */
    val playlists: Flow<List<PlaylistItem>> = dao.playlists()
        .map { rows -> rows.map { PlaylistItem(it.id, it.name, it.trackCount) } }
        .flowOn(Dispatchers.Default)

    /** One playlist; null once it is deleted. */
    fun playlist(id: Long): Flow<PlaylistItem?> = playlists.map { list -> list.firstOrNull { it.id == id } }

    /**
     * The tracks of a playlist in order. The index in the list is the index [removeAt] and [move]
     * take. A track that was deleted from the library is no longer listed.
     */
    fun tracks(id: Long): Flow<List<SongItem>> = dao.tracks(id)
        .map { rows -> rows.map { it.track.toSongItem() } }
        .flowOn(Dispatchers.Default)

    /** Creates a playlist, optionally holding [trackIds], and returns its id. [name] must not be blank. */
    suspend fun create(name: String, trackIds: List<Long> = emptyList()): Long =
        dao.create(requireName(name), trackIds, now())

    suspend fun rename(id: Long, name: String) = dao.rename(id, requireName(name), now())

    suspend fun delete(id: Long) = dao.delete(id)

    /** Appends [trackIds] in the given order. Tracks already in the playlist are added again. */
    suspend fun addTracks(id: Long, trackIds: List<Long>) = dao.addTracks(id, trackIds, now())

    suspend fun removeAt(id: Long, index: Int) = dao.removeAt(id, index, now())

    /** Moves the entry at [from] so that it ends up at index [to]. */
    suspend fun move(id: Long, from: Int, to: Int) = dao.move(id, from, to, now())

    private fun requireName(name: String): String {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "A playlist needs a name" }
        return trimmed
    }
}
