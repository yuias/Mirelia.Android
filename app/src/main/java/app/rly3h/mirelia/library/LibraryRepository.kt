package app.rly3h.mirelia.library

import app.rly3h.mirelia.library.db.AlbumRow
import app.rly3h.mirelia.library.db.ArtistRow
import app.rly3h.mirelia.library.db.TrackDao
import app.rly3h.mirelia.library.db.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * One track as a list row. [path] is the media id to play it by. [artworkPath] is the path
 * to load artwork from, or null when the file has none.
 */
data class SongItem(
    val path: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val trackNumber: Int?,
    val discNumber: Int?,
    val artworkPath: String?,
    val year: Int? = null,
    /** The row id of the track, which playlists refer to. */
    val id: Long = 0,
)

/**
 * One album. [artworkPath] is the path of its first track that has artwork, if any; [year] is
 * the earliest year among its tracks.
 */
data class AlbumItem(
    val albumKey: String,
    val title: String?,
    val artist: String?,
    val trackCount: Int,
    val artworkPath: String?,
    val year: Int? = null,
)

data class ArtistItem(
    val artistKey: String,
    val name: String?,
    val albumCount: Int,
    val trackCount: Int,
)

/**
 * The library as the UI reads it. The flows re-emit when the database changes, and the
 * mapping to row models runs off the collector's thread.
 */
class LibraryRepository(private val dao: TrackDao) {
    val songs: Flow<List<SongItem>> = dao.songs().mapRows(TrackEntity::toSongItem)

    val albums: Flow<List<AlbumItem>> = dao.albums().mapRows(::albumItem)

    val artists: Flow<List<ArtistItem>> = dao.artists().mapRows(::artistItem)

    /** The tracks of an album, ordered by disc, track number, then title. */
    fun albumTracks(albumKey: String): Flow<List<SongItem>> = dao.albumTracks(albumKey).mapRows(TrackEntity::toSongItem)

    /** The albums that have at least one track listed under this artist. */
    fun artistAlbums(artistKey: String): Flow<List<AlbumItem>> = dao.artistAlbums(artistKey).mapRows(::albumItem)

    /** Every track listed under this artist, ordered by album, disc, track number, then title. */
    fun artistTracks(artistKey: String): Flow<List<SongItem>> = dao.artistTracks(artistKey).mapRows(TrackEntity::toSongItem)

    /** Every track of these albums: the albums in the given order, each in [albumTracks] order. */
    suspend fun tracksOfAlbums(albumKeys: List<String>): List<SongItem> =
        inKeyOrder(albumKeys, dao.tracksOfAlbums(albumKeys), TrackEntity::albumKey)

    /** Every track of these artists: the artists in the given order, each in [artistTracks] order. */
    suspend fun tracksOfArtists(artistKeys: List<String>): List<SongItem> =
        inKeyOrder(artistKeys, dao.tracksOfArtists(artistKeys), TrackEntity::artistKey)

    // groupBy keeps each group in the database's order.
    private fun inKeyOrder(keys: List<String>, rows: List<TrackEntity>, key: (TrackEntity) -> String): List<SongItem> {
        val byKey = rows.groupBy(key)
        return keys.flatMap { byKey[it].orEmpty() }.map(TrackEntity::toSongItem)
    }

    private fun <T, R> Flow<List<T>>.mapRows(transform: (T) -> R): Flow<List<R>> =
        map { rows -> rows.map(transform) }.flowOn(Dispatchers.Default)

    private fun albumItem(row: AlbumRow) = AlbumItem(
        albumKey = row.albumKey,
        title = row.album?.takeIf { it.isNotBlank() },
        artist = row.artist?.takeIf { it.isNotBlank() },
        trackCount = row.trackCount,
        artworkPath = row.artworkPath,
        year = row.year,
    )

    private fun artistItem(row: ArtistRow) = ArtistItem(
        artistKey = row.artistKey,
        name = row.name?.takeIf { it.isNotBlank() },
        albumCount = row.albumCount,
        trackCount = row.trackCount,
    )
}

internal fun TrackEntity.toSongItem() = SongItem(
    path = path,
    title = title,
    artist = artist?.takeIf { it.isNotBlank() },
    album = album?.takeIf { it.isNotBlank() },
    durationMs = durationMs,
    trackNumber = trackNumber,
    discNumber = discNumber,
    artworkPath = path.takeIf { hasArtwork },
    year = year,
    id = id,
)
