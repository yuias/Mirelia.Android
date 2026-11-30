package app.rly3h.mirelia.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import app.rly3h.mirelia.library.db.SavedQueueDao
import app.rly3h.mirelia.settings.SavedQueueState
import app.rly3h.mirelia.settings.SettingsStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The play queue as it is saved: [paths] in queue order, with the current entry and its position. */
data class QueueSnapshot(
    val paths: List<String>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeat: RepeatMode,
)

/**
 * A saved queue that went through the resolver. [items] holds the entries the library still
 * knows, with the start index and position moved accordingly. The shuffle order is not saved, so
 * a restored shuffle queue gets a new permutation with the current entry first.
 */
@OptIn(UnstableApi::class)
class RestoredQueue(val items: MediaSession.MediaItemsWithStartPosition, val shuffle: Boolean, val repeat: RepeatMode)

/**
 * Keeps the last play queue across process death: the paths in Room, and the index, position,
 * shuffle and repeat in [settings]. Saves and restores are serialized, so a restore never sees
 * half of a save.
 */
class QueuePersistence(private val dao: SavedQueueDao, private val settings: SettingsStore) {
    private val lock = Mutex()

    /** Stores [snapshot]. An empty queue clears what is saved. */
    suspend fun save(snapshot: QueueSnapshot) = lock.withLock {
        if (snapshot.paths.isEmpty()) {
            // The state goes first: without paths a leftover state means nothing.
            settings.setSavedQueueState(null)
            dao.replace(emptyList())
        } else {
            // The paths go first, so a state is never stored for paths that are not there yet.
            dao.replace(snapshot.paths)
            settings.setSavedQueueState(
                SavedQueueState(snapshot.index, snapshot.positionMs, snapshot.shuffle, snapshot.repeat.name),
            )
        }
    }

    /**
     * The saved queue with every path that [resolver] does not return dropped, or null when
     * nothing is saved or nothing is left. Paths go through the resolver, so only library tracks
     * can come back.
     */
    @OptIn(UnstableApi::class)
    suspend fun restore(resolver: TrackResolver): RestoredQueue? {
        val (state, paths) = lock.withLock { settings.savedQueueState() to dao.paths() }
        if (state == null || paths.isEmpty()) return null
        val resolved = resolver.resolve(paths)
        if (resolved.isEmpty()) return null
        // A state out of step with the paths (a save was cut short) still starts the queue.
        val index = state.index.coerceIn(paths.indices)
        val items = withStart(paths, resolved, index, state.positionMs.coerceAtLeast(0))
        val repeat = RepeatMode.entries.firstOrNull { it.name == state.repeat } ?: RepeatMode.OFF
        return RestoredQueue(items, state.shuffle, repeat)
    }
}
