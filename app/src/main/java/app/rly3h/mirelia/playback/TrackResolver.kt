package app.rly3h.mirelia.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import app.rly3h.mirelia.library.db.TrackDao
import app.rly3h.mirelia.library.db.TrackEntity
import com.google.common.collect.ImmutableList

/**
 * Turns the media ids a controller sends (absolute file paths) into playable [MediaItem]s.
 *
 * It validates external input: only paths the library knows are returned, so a connected
 * controller cannot make the engine open arbitrary paths. Unknown ids are dropped, and the
 * rest keep their order and any repeats. Each returned item's `mediaId` is exactly the
 * requested id, never a normalised form of it: the start index of a request is remapped by
 * matching ids.
 */
fun interface TrackResolver {
    suspend fun resolve(mediaIds: List<String>): List<MediaItem>
}

/**
 * Resolves ids against the Room library. A path is known only when a row has exactly that
 * `path`: the query and the lookup both compare the full string, not [app.rly3h.mirelia.library.PathKey],
 * so a case, `..` or Unicode-form variant of a known path is dropped like any other unknown id.
 * Room runs suspend queries on its own executor, so this never blocks the caller's thread.
 */
class RoomTrackResolver(private val dao: TrackDao) : TrackResolver {
    override suspend fun resolve(mediaIds: List<String>): List<MediaItem> {
        val known = dao.byPaths(mediaIds.distinct()).associateBy { it.path }
        return mediaIds.mapNotNull { id -> known[id]?.let(::toMediaItem) }
    }

    private fun toMediaItem(track: TrackEntity): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist?.takeIf { it.isNotBlank() })
            .setAlbumTitle(track.album?.takeIf { it.isNotBlank() })
            .setAlbumArtist(track.albumArtist?.takeIf { it.isNotBlank() })
            .setTrackNumber(track.trackNumber)
            .setDiscNumber(track.discNumber)
            .setDurationMs(track.durationMs.takeIf { it > 0 })
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build()
        // The id is the row's path, which equals the requested id because only exact matches are kept.
        return MediaItem.Builder().setMediaId(track.path).setMediaMetadata(metadata).build()
    }
}

/**
 * [resolved] with the start index and position of a set-media-items request. [resolved] is
 * [ids] with unknown ids dropped and the order kept. If the requested start item itself was
 * dropped, the next kept item starts instead (the last kept item when none follows), from
 * its default position, because the requested position belongs to another track.
 */
@OptIn(UnstableApi::class)
internal fun withStart(
    ids: List<String>,
    resolved: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
): MediaSession.MediaItemsWithStartPosition {
    val items = ImmutableList.copyOf(resolved)
    if (items.isEmpty() || startIndex !in ids.indices) {
        return MediaSession.MediaItemsWithStartPosition(items, C.INDEX_UNSET, C.TIME_UNSET)
    }
    var kept = 0
    var keptBeforeStart = 0
    var startKept = false
    for ((i, id) in ids.withIndex()) {
        if (kept < items.size && items[kept].mediaId == id) {
            if (i < startIndex) keptBeforeStart++
            if (i == startIndex) startKept = true
            kept++
        }
    }
    return MediaSession.MediaItemsWithStartPosition(
        items,
        keptBeforeStart.coerceAtMost(items.size - 1),
        if (startKept) startPositionMs else C.TIME_UNSET,
    )
}
