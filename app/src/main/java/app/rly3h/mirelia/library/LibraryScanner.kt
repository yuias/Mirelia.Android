package app.rly3h.mirelia.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import app.rly3h.mirelia.library.db.TrackDao
import app.rly3h.mirelia.library.db.TrackEntity
import app.rly3h.mirelia.library.db.albumKey
import app.rly3h.mirelia.library.db.artistKey
import app.rly3h.mirelia.settings.SettingsStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Reads one file's tags; null when the file cannot be read. Blocks, so call it off the main thread. */
internal fun interface TagReader {
    fun read(path: String, hintTld: String?): TagResult?
}

/** Where the scanner learns which audio files exist. Both calls block. */
internal interface DiscoverySource {
    /**
     * Whether the source may list files. Without that permission MediaStore lists nothing, which a
     * scan would take for a library with every file deleted.
     */
    fun canRead(): Boolean

    /** A value per storage volume that changes whenever that volume's media changes. */
    fun generations(): Map<String, Long>

    /** Every indexed audio file, or null when the source gives no answer, which must not be taken for an empty library. */
    fun queryAll(): List<DiscoveredFile>?

    /**
     * Whether the indexed file at [path] is certainly gone: it lies on a mounted volume that is
     * one of [listedVolumes] (this scan's volume names), and the file no longer exists. A file
     * that is merely not listed, as when a volume is ejected or MediaStore rebuilds its index,
     * is not gone, and deleting its row would also delete it from every playlist.
     */
    fun isGone(path: String, listedVolumes: Set<String>): Boolean
}

/** MediaStore as the discovery source. */
internal class MediaStoreDiscovery(private val context: Context) : DiscoverySource {
    private val source = MediaStoreSource(context.contentResolver)

    override fun canRead() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    override fun generations(): Map<String, Long> =
        MediaStore.getExternalVolumeNames(context).associateWith { MediaStore.getGeneration(context, it) }

    override fun queryAll(): List<DiscoveredFile>? = source.queryAll()

    override fun isGone(path: String, listedVolumes: Set<String>): Boolean {
        val volumes = context.getSystemService(StorageManager::class.java).storageVolumes
        val onListedVolume = volumes.any { volume ->
            volume.state == Environment.MEDIA_MOUNTED &&
                volume.mediaStoreVolumeName in listedVolumes &&
                volume.directory?.let { path.startsWith(it.path + "/") } == true
        }
        return onListedVolume && !File(path).exists()
    }
}

/**
 * Keeps the Room index of audio files in step with [source]. A file is read only when it is new,
 * its mtime or size changed, or a charset-hint re-read selects it; `scan(force = true)` skips the
 * generation check but not this per-file rule.
 */
internal class LibraryScanner(
    private val source: DiscoverySource,
    private val tags: TagReader,
    private val dao: TrackDao,
    private val settings: SettingsStore,
    private val readDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(READ_PARALLELISM),
) {
    // Scans triggered from different places (start-up, pull-to-refresh, a hint change) must not interleave.
    private val lock = Mutex()

    /** Scans unless the source cannot be read or no volume's MediaStore generation moved since the last completed scan. */
    suspend fun scanIfChanged() = scan(force = false)

    /** Scans; with [force] it does so even when the generations are unchanged. */
    suspend fun scan(force: Boolean) = lock.withLock {
        if (!source.canRead()) return@withLock
        val generations = withContext(readDispatcher) { source.generations() }
        // An empty map means generations are unavailable, so it cannot prove anything is unchanged.
        if (!force && generations.isNotEmpty() && generations == settings.mediaGenerations()) return@withLock
        execute(generations, reread = emptySet())
    }

    /**
     * Re-reads the rows that were decoded with a legacy charset or contain U+FFFD, after the charset
     * hint changed, together with whatever else changed on disk.
     */
    suspend fun rereadLegacyRows() = lock.withLock {
        if (!source.canRead()) return@withLock
        val generations = withContext(readDispatcher) { source.generations() }
        execute(generations, reread = dao.legacyPaths().toSet())
    }

    private suspend fun execute(generations: Map<String, Long>, reread: Set<String>) {
        // Without an answer nothing is changed, and the generations stay unstored so the next scan runs.
        val discovered = withContext(readDispatcher) { source.queryAll() } ?: return
        val existing = dao.fileKeys().associate { it.path to FileKey(it.mtimeSec, it.sizeBytes) }
        val plan = ScanPlanner.plan(existing, discovered, reread)
        val hintTld = settings.charsetHint.first().resolveTld()

        val gone = withContext(readDispatcher) { plan.toDelete.filter { source.isGone(it, generations.keys) } }
        if (gone.isNotEmpty()) dao.deleteByPaths(gone)
        for (batch in plan.toRead.chunked(BATCH_SIZE)) {
            val entities = coroutineScope {
                batch.map { file -> async(readDispatcher) { toEntity(file, tags.read(file.path, hintTld)) } }.awaitAll()
            }
            dao.upsertAll(entities)
        }
        // Stored last, from the values read before the query, so an interrupted scan runs again.
        settings.setMediaGenerations(generations)
    }

    private fun toEntity(file: DiscoveredFile, tag: TagResult?): TrackEntity {
        val album = tag?.album.orAbsent()
        val albumArtist = tag?.albumArtist.orAbsent()
        val artist = tag?.artist.orAbsent()
        return TrackEntity(
            mediaStoreId = file.mediaStoreId,
            path = file.path,
            pathKey = PathKey.of(file.path),
            sizeBytes = file.sizeBytes,
            mtimeSec = file.mtimeSec,
            title = tag?.title.orAbsent() ?: fileTitle(file.path),
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            genre = tag?.genre.orAbsent(),
            year = tag?.year,
            trackNumber = tag?.trackNumber,
            discNumber = tag?.discNumber,
            durationMs = tag?.durationMs?.takeIf { it > 0 } ?: file.durationMs,
            sampleRate = tag?.sampleRate ?: 0,
            channels = tag?.channels ?: 0,
            bitDepth = tag?.bitDepth,
            hasArtwork = tag?.hasArtwork ?: false,
            legacyEncoding = tag?.legacyEncoding,
            albumKey = albumKey(albumArtist, album, file.path),
            artistKey = artistKey(albumArtist, artist),
        )
    }

    private companion object {
        const val READ_PARALLELISM = 2
        const val BATCH_SIZE = 200

        /** Blank text is stored as null, so "" and null never mean different things. */
        fun String?.orAbsent(): String? = this?.takeUnless { it.isBlank() }

        fun fileTitle(path: String): String {
            val name = path.substringAfterLast('/')
            return name.substringBeforeLast('.').ifBlank { name }
        }
    }
}
