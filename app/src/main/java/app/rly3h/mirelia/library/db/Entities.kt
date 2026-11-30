package app.rly3h.mirelia.library.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.rly3h.mirelia.library.PathKey
import java.util.Locale

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["path"], unique = true),
        Index("pathKey"),
        Index("albumKey"),
        Index("artistKey"),
    ],
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaStoreId: Long,
    val path: String,
    /** [PathKey.of] of [path]. */
    val pathKey: String,
    val sizeBytes: Long,
    val mtimeSec: Long,
    /** Never empty: falls back to the file name without its extension. */
    val title: String,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val genre: String?,
    val year: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int?,
    val hasArtwork: Boolean,
    /** Name of the legacy charset the tags were decoded with, or null when they were not. */
    val legacyEncoding: String?,
    /** See [albumKey]. */
    val albumKey: String,
    /** See [artistKey]. */
    val artistKey: String,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "playlist_entries",
    primaryKeys = ["playlistId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("trackId")],
)
data class PlaylistEntryEntity(val playlistId: Long, val position: Int, val trackId: Long)

@Entity(tableName = "m3u_sources", indices = [Index(value = ["uri"], unique = true)])
data class M3uSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uri: String,
    val isTree: Boolean,
    val displayName: String,
)

@Entity(tableName = "saved_queue")
data class SavedQueueEntity(@PrimaryKey val position: Int, val path: String)

private const val KEY_SEPARATOR = '\u0000'

/**
 * The album a track belongs to. With an album artist, tracks group across folders. Without
 * one they group by folder, which keeps a compilation together but not two different
 * albums of the same name in different folders. Blank values count as absent.
 */
fun albumKey(albumArtist: String?, album: String?, path: String): String {
    val albumPart = KEY_SEPARATOR + (album ?: "").lowercase(Locale.ROOT)
    val artist = albumArtist?.takeUnless { it.isBlank() }
    return if (artist != null) {
        "aa:" + artist.lowercase(Locale.ROOT) + albumPart
    } else {
        "dir:" + PathKey.parentDir(path) + albumPart
    }
}

/** The artist a track is listed under: the album artist, falling back to the track artist. */
fun artistKey(albumArtist: String?, artist: String?): String =
    (albumArtist?.takeUnless { it.isBlank() } ?: artist ?: "").lowercase(Locale.ROOT)
