package app.rly3h.mirelia.library.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** One playlist with the number of entries it has. */
data class PlaylistRow(val id: Long, val name: String, val trackCount: Int)

/** A playlist entry with the track it refers to. */
data class PlaylistTrackRow(val position: Int, @Embedded val track: TrackEntity)

// See CHUNK in TrackDao: keeps every statement far below SQLite's bound-variable limit.
private const val CHUNK = 500

/**
 * Playlists and their entries. The primary key of an entry is (playlistId, position), so every
 * edit reads the ordered entries, changes the list and writes it back at positions 0 until n,
 * all in one transaction. Positions are not edited in place, which would collide on the key.
 *
 * Deleting a track cascades to its entries and leaves a gap in the stored positions. Indices
 * taken by [removeAt] and [move] therefore count entries in order, not stored positions.
 */
@Dao
abstract class PlaylistDao {
    @Query(
        """
        SELECT p.id AS id, p.name AS name, COUNT(e.position) AS trackCount
        FROM playlists p LEFT JOIN playlist_entries e ON e.playlistId = p.id
        GROUP BY p.id
        ORDER BY p.name COLLATE NOCASE, p.id
        """,
    )
    abstract fun playlists(): Flow<List<PlaylistRow>>

    @Query(
        """
        SELECT e.position AS position, t.* FROM playlist_entries e
        JOIN tracks t ON t.id = e.trackId
        WHERE e.playlistId = :playlistId
        ORDER BY e.position
        """,
    )
    abstract fun tracks(playlistId: Long): Flow<List<PlaylistTrackRow>>

    @Insert
    protected abstract suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Insert
    protected abstract suspend fun insertEntries(entries: List<PlaylistEntryEntity>)

    @Query("SELECT trackId FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position")
    protected abstract suspend fun entryTrackIds(playlistId: Long): List<Long>

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId")
    protected abstract suspend fun clearEntries(playlistId: Long)

    @Query("SELECT id FROM playlists WHERE id = :playlistId")
    protected abstract suspend fun playlistIds(playlistId: Long): List<Long>

    @Query("SELECT id FROM tracks WHERE id IN (:ids)")
    protected abstract suspend fun existingTrackIds(ids: List<Long>): List<Long>

    @Query("UPDATE playlists SET updatedAtMs = :nowMs WHERE id = :playlistId")
    protected abstract suspend fun touch(playlistId: Long, nowMs: Long)

    @Query("UPDATE playlists SET name = :name, updatedAtMs = :nowMs WHERE id = :playlistId")
    abstract suspend fun rename(playlistId: Long, name: String, nowMs: Long)

    /** Deletes the playlist; its entries cascade. */
    @Query("DELETE FROM playlists WHERE id = :playlistId")
    abstract suspend fun delete(playlistId: Long)

    /** Creates a playlist holding [trackIds] (those that exist) in order, and returns its id. */
    @Transaction
    open suspend fun create(name: String, trackIds: List<Long>, nowMs: Long): Long {
        val id = insertPlaylist(PlaylistEntity(name = name, createdAtMs = nowMs, updatedAtMs = nowMs))
        writeEntries(id, withoutMissing(trackIds))
        return id
    }

    /** Appends [trackIds] in order; ids of deleted tracks are skipped, and so is a deleted playlist. */
    @Transaction
    open suspend fun addTracks(playlistId: Long, trackIds: List<Long>, nowMs: Long) {
        if (playlistIds(playlistId).isEmpty()) return
        writeEntries(playlistId, entryTrackIds(playlistId) + withoutMissing(trackIds))
        touch(playlistId, nowMs)
    }

    /** Removes the entry at [index] of the ordered entries; an index out of range does nothing. */
    @Transaction
    open suspend fun removeAt(playlistId: Long, index: Int, nowMs: Long) {
        val ids = entryTrackIds(playlistId).toMutableList()
        if (index !in ids.indices) return
        ids.removeAt(index)
        writeEntries(playlistId, ids)
        touch(playlistId, nowMs)
    }

    /** Moves the entry at [from] so that it ends up at index [to]; indices out of range do nothing. */
    @Transaction
    open suspend fun move(playlistId: Long, from: Int, to: Int, nowMs: Long) {
        val ids = entryTrackIds(playlistId).toMutableList()
        if (from !in ids.indices || to !in ids.indices) return
        ids.add(to, ids.removeAt(from))
        writeEntries(playlistId, ids)
        touch(playlistId, nowMs)
    }

    private suspend fun writeEntries(playlistId: Long, trackIds: List<Long>) {
        clearEntries(playlistId)
        insertEntries(trackIds.mapIndexed { position, trackId -> PlaylistEntryEntity(playlistId, position, trackId) })
    }

    // The same id can occur more than once, so the original list is filtered, not the query result.
    private suspend fun withoutMissing(trackIds: List<Long>): List<Long> {
        val existing = HashSet<Long>()
        trackIds.distinct().chunked(CHUNK).forEach { existing += existingTrackIds(it) }
        return trackIds.filter { it in existing }
    }
}
