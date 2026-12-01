package app.rly3h.mirelia.library.db

import androidx.room.Dao
import androidx.room.MapColumn
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** The change-detection key of an indexed file. */
data class FileKeyRow(val path: String, val mtimeSec: Long, val sizeBytes: Long)

/** One album: the tracks sharing an `albumKey`. */
data class AlbumRow(
    val albumKey: String,
    val album: String?,
    /** The album artist, falling back to the track artist. */
    val artist: String?,
    val trackCount: Int,
    /** Path of the first track (in disc and track order) that has artwork, if any. */
    val artworkPath: String?,
    /** The earliest year among the tracks. */
    val year: Int?,
)

/** One artist: the tracks sharing an `artistKey`. */
data class ArtistRow(
    val artistKey: String,
    val name: String?,
    val albumCount: Int,
    val trackCount: Int,
)

// SQLite allows 32766 bound variables on the platform versions this app supports. A smaller
// chunk keeps every statement far below that, so a whole-library delete cannot fail.
private const val CHUNK = 500

@Dao
abstract class TrackDao {
    /** Inserts new tracks and updates existing ones by unique `path`, keeping their `id`. */
    @Transaction
    open suspend fun upsertAll(tracks: List<TrackEntity>) {
        // The last entry wins when a batch repeats a path.
        val byPath = tracks.associateBy { it.path }
        val ids = HashMap<String, Long>(byPath.size)
        byPath.keys.chunked(CHUNK).forEach { chunk ->
            idsByPath(chunk).forEach { ids[it.path] = it.id }
        }
        upsertRows(byPath.values.map { it.copy(id = ids[it.path] ?: 0) })
    }

    @Upsert
    protected abstract suspend fun upsertRows(tracks: List<TrackEntity>)

    @Query("SELECT id, path FROM tracks WHERE path IN (:paths)")
    protected abstract suspend fun idsByPath(paths: List<String>): List<IdPath>

    protected data class IdPath(val id: Long, val path: String)

    /** Deletes the tracks with these paths; playlist entries referring to them cascade. */
    @Transaction
    open suspend fun deleteByPaths(paths: List<String>) {
        paths.chunked(CHUNK).forEach { deleteChunk(it) }
    }

    @Query("DELETE FROM tracks WHERE path IN (:paths)")
    protected abstract suspend fun deleteChunk(paths: List<String>)

    @Query("SELECT path, mtimeSec, sizeBytes FROM tracks")
    abstract suspend fun fileKeys(): List<FileKeyRow>

    /**
     * Paths of the rows whose text came from a legacy charset or contains U+FFFD, the ones a
     * different charset hint can change.
     */
    @Query(
        """
        SELECT path FROM tracks
        WHERE legacyEncoding IS NOT NULL
           OR instr(title, char(65533)) > 0 OR instr(artist, char(65533)) > 0
           OR instr(album, char(65533)) > 0 OR instr(albumArtist, char(65533)) > 0
           OR instr(genre, char(65533)) > 0
        """,
    )
    abstract suspend fun legacyPaths(): List<String>

    @Query("SELECT * FROM tracks ORDER BY title COLLATE NOCASE, id")
    abstract fun songs(): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT t.albumKey AS albumKey,
               MAX(t.album) AS album,
               COALESCE(MAX(t.albumArtist), MAX(t.artist)) AS artist,
               COUNT(*) AS trackCount,
               MIN(t.year) AS year,
               (SELECT a.path FROM tracks a
                 WHERE a.albumKey = t.albumKey AND a.hasArtwork = 1
                 ORDER BY COALESCE(a.discNumber, 0), COALESCE(a.trackNumber, 0), a.id
                 LIMIT 1) AS artworkPath
        FROM tracks t
        GROUP BY t.albumKey
        ORDER BY MAX(t.album) COLLATE NOCASE, t.albumKey
        """,
    )
    abstract fun albums(): Flow<List<AlbumRow>>

    @Query(
        """
        SELECT * FROM tracks WHERE albumKey = :albumKey
        ORDER BY COALESCE(discNumber, 0), COALESCE(trackNumber, 0), title COLLATE NOCASE, id
        """,
    )
    abstract fun albumTracks(albumKey: String): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT artistKey,
               COALESCE(MAX(albumArtist), MAX(artist)) AS name,
               COUNT(DISTINCT albumKey) AS albumCount,
               COUNT(*) AS trackCount
        FROM tracks
        GROUP BY artistKey
        ORDER BY artistKey
        """,
    )
    abstract fun artists(): Flow<List<ArtistRow>>

    @Query(
        """
        SELECT t.albumKey AS albumKey,
               MAX(t.album) AS album,
               COALESCE(MAX(t.albumArtist), MAX(t.artist)) AS artist,
               COUNT(*) AS trackCount,
               MIN(t.year) AS year,
               (SELECT a.path FROM tracks a
                 WHERE a.albumKey = t.albumKey AND a.hasArtwork = 1
                 ORDER BY COALESCE(a.discNumber, 0), COALESCE(a.trackNumber, 0), a.id
                 LIMIT 1) AS artworkPath
        FROM tracks t
        WHERE t.artistKey = :artistKey
        GROUP BY t.albumKey
        ORDER BY MAX(t.album) COLLATE NOCASE, t.albumKey
        """,
    )
    abstract fun artistAlbums(artistKey: String): Flow<List<AlbumRow>>

    @Query(
        """
        SELECT * FROM tracks WHERE artistKey = :artistKey
        ORDER BY album COLLATE NOCASE, COALESCE(discNumber, 0), COALESCE(trackNumber, 0),
                 title COLLATE NOCASE, id
        """,
    )
    abstract fun artistTracks(artistKey: String): Flow<List<TrackEntity>>

    /** The tracks of these albums, each album's in [albumTracks] order; the albums come in no particular order. */
    suspend fun tracksOfAlbums(albumKeys: List<String>): List<TrackEntity> =
        albumKeys.chunked(CHUNK).flatMap { tracksOfAlbumsChunk(it) }

    @Query(
        """
        SELECT * FROM tracks WHERE albumKey IN (:albumKeys)
        ORDER BY COALESCE(discNumber, 0), COALESCE(trackNumber, 0), title COLLATE NOCASE, id
        """,
    )
    protected abstract suspend fun tracksOfAlbumsChunk(albumKeys: List<String>): List<TrackEntity>

    /** The tracks of these artists, each artist's in [artistTracks] order; the artists come in no particular order. */
    suspend fun tracksOfArtists(artistKeys: List<String>): List<TrackEntity> =
        artistKeys.chunked(CHUNK).flatMap { tracksOfArtistsChunk(it) }

    @Query(
        """
        SELECT * FROM tracks WHERE artistKey IN (:artistKeys)
        ORDER BY album COLLATE NOCASE, COALESCE(discNumber, 0), COALESCE(trackNumber, 0),
                 title COLLATE NOCASE, id
        """,
    )
    protected abstract suspend fun tracksOfArtistsChunk(artistKeys: List<String>): List<TrackEntity>

    /** The tracks with these paths, in no particular order. */
    suspend fun byPaths(paths: List<String>): List<TrackEntity> =
        paths.chunked(CHUNK).flatMap { byPathsChunk(it) }

    @Query("SELECT * FROM tracks WHERE path IN (:paths)")
    protected abstract suspend fun byPathsChunk(paths: List<String>): List<TrackEntity>

    /** `pathKey` to `path`, for resolving m3u entries. */
    @Query("SELECT pathKey, path FROM tracks")
    abstract suspend fun pathKeyIndex(): Map<
        @MapColumn(columnName = "pathKey") String,
        @MapColumn(columnName = "path") String,
        >
}
