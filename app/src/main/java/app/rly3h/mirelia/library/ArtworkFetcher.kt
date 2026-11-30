package app.rly3h.mirelia.library

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer

/** The Coil request data for the embedded artwork of the audio file at [path]. */
data class MireliaArt(val path: String)

/** Reads the embedded artwork bytes of an audio file; null when it has none or cannot be read. */
fun interface ArtworkSource {
    /** Blocks on file I/O, so call it from a background thread. */
    fun read(path: String): ByteArray?
}

/** The cache key of the artwork of the file at [path]: the modification time and size make a re-tagged file a new key. */
internal fun artworkCacheKey(path: String): String {
    val file = File(path)
    return "$path|${file.lastModified()}|${file.length()}"
}

/** The file has no readable embedded artwork. Coil reports it as an error result. */
class NoArtworkException(path: String) : IOException("No embedded artwork in $path")

/**
 * Coil [Fetcher] for [MireliaArt]. Coil's memory cache is keyed by [Key]. Both it and the disk
 * cache, when the image loader has one, use a key that holds the file's modification time and
 * size ([artworkCacheKey]), so a re-tagged file is read again. The disk cache holds the raw
 * embedded bytes.
 */
class ArtworkFetcher(
    private val data: MireliaArt,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val source: ArtworkSource,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(ioDispatcher) {
        val cache = imageLoader.diskCache
        val key = artworkCacheKey(data.path)

        if (cache != null && options.diskCachePolicy.readEnabled) {
            cache.openSnapshot(key)?.let { snapshot ->
                return@withContext SourceFetchResult(
                    ImageSource(snapshot.data, cache.fileSystem, key, snapshot),
                    null,
                    DataSource.DISK,
                )
            }
        }

        val bytes = source.read(data.path)?.takeIf { it.isNotEmpty() } ?: throw NoArtworkException(data.path)

        if (cache != null && options.diskCachePolicy.writeEnabled) {
            val editor = cache.openEditor(key)
            if (editor != null) {
                var committed = false
                try {
                    cache.fileSystem.write(editor.data) { write(bytes) }
                    val snapshot = editor.commitAndOpenSnapshot()
                    committed = true
                    if (snapshot != null) {
                        return@withContext SourceFetchResult(
                            ImageSource(snapshot.data, cache.fileSystem, key, snapshot),
                            null,
                            DataSource.DISK,
                        )
                    }
                } catch (e: IOException) {
                    // A failed cache write must not fail the image; serve the bytes in memory.
                } finally {
                    // An editor left open would block every later write of this key.
                    if (!committed) editor.abort()
                }
            }
        }
        SourceFetchResult(ImageSource(Buffer().write(bytes), options.fileSystem), null, DataSource.DISK)
    }

    /**
     * Every fetch reads a whole embedded image into memory, so [ioDispatcher] should limit how
     * many run at once; a grid that scrolls fast would otherwise hold dozens of them.
     */
    class Factory(
        private val source: ArtworkSource,
        private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : Fetcher.Factory<MireliaArt> {
        override fun create(data: MireliaArt, options: Options, imageLoader: ImageLoader): Fetcher =
            ArtworkFetcher(data, options, imageLoader, source, ioDispatcher)
    }

    /** The memory cache key: the path with the file's modification time and size, so a retag shows its new artwork. */
    object Key : Keyer<MireliaArt> {
        override fun key(data: MireliaArt, options: Options): String = "mireliaart:${artworkCacheKey(data.path)}"
    }
}
