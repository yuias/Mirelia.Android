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

/** The file has no readable embedded artwork. Coil reports it as an error result. */
class NoArtworkException(path: String) : IOException("No embedded artwork in $path")

/**
 * Coil [Fetcher] for [MireliaArt]. Coil's memory cache is keyed by [Key]. The disk cache,
 * when the image loader has one, holds the raw embedded bytes under a key that also holds the
 * file's modification time and size, so a re-tagged file is read again.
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
        val file = File(data.path)
        val key = "${data.path}|${file.lastModified()}|${file.length()}"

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
                try {
                    cache.fileSystem.write(editor.data) { write(bytes) }
                    editor.commitAndOpenSnapshot()?.let { snapshot ->
                        return@withContext SourceFetchResult(
                            ImageSource(snapshot.data, cache.fileSystem, key, snapshot),
                            null,
                            DataSource.DISK,
                        )
                    }
                } catch (e: IOException) {
                    // A failed cache write must not fail the image; serve the bytes in memory.
                    editor.abort()
                }
            }
        }
        SourceFetchResult(ImageSource(Buffer().write(bytes), options.fileSystem), null, DataSource.DISK)
    }

    class Factory(private val source: ArtworkSource) : Fetcher.Factory<MireliaArt> {
        override fun create(data: MireliaArt, options: Options, imageLoader: ImageLoader): Fetcher =
            ArtworkFetcher(data, options, imageLoader, source)
    }

    /** The memory cache key: the path alone, because a new file path means new artwork. */
    object Key : Keyer<MireliaArt> {
        override fun key(data: MireliaArt, options: Options): String = "mireliaart:${data.path}"
    }
}
