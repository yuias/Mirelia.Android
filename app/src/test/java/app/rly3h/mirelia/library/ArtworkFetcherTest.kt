package app.rly3h.mirelia.library

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.fetch.SourceFetchResult
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Sink
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ArtworkFetcherTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reads = mutableListOf<String>()

    private fun png(width: Int = 8, height: Int = 8): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun source(art: Map<String, ByteArray>) = ArtworkSource { path ->
        reads += path
        art[path]
    }

    private fun loader(source: ArtworkSource, diskCache: DiskCache? = null) = ImageLoader.Builder(context)
        .components {
            add(ArtworkFetcher.Key)
            add(ArtworkFetcher.Factory(source))
        }
        .diskCache(diskCache)
        .build()

    @Test
    fun returnsImageForEmbeddedBytes() = runBlocking {
        val bytes = png(8, 4)
        val loader = loader(source(mapOf("/music/a.flac" to bytes)))

        val result = loader.execute(ImageRequest.Builder(context).data(MireliaArt("/music/a.flac")).build())

        assertTrue(result.toString(), result is SuccessResult)
        val image = (result as SuccessResult).image
        assertEquals(8, image.width)
        assertEquals(4, image.height)
        assertEquals(listOf("/music/a.flac"), reads)
    }

    @Test
    fun returnsErrorWhenNoArtwork() = runBlocking {
        val loader = loader(source(emptyMap()))

        val result = loader.execute(ImageRequest.Builder(context).data(MireliaArt("/music/none.flac")).build())

        assertTrue(result is ErrorResult)
        assertTrue((result as ErrorResult).throwable is NoArtworkException)
    }

    @Test
    fun treatsEmptyBytesAsNoArtwork() = runBlocking {
        val loader = loader(source(mapOf("/music/empty.flac" to ByteArray(0))))

        val result = loader.execute(ImageRequest.Builder(context).data(MireliaArt("/music/empty.flac")).build())

        assertTrue(result is ErrorResult)
    }

    @Test
    fun readsTheFileOnceWhenTheDiskCacheHoldsIt() = runBlocking {
        val bytes = png()
        val cache = DiskCache.Builder().directory(folder.newFolder("art").toOkioPath()).maxSizeBytes(1L shl 20).build()
        val source = source(mapOf("/music/a.flac" to bytes))
        val loader = loader(source, cache)

        repeat(2) {
            val result = ArtworkFetcher(MireliaArt("/music/a.flac"), Options(context), loader, source).fetch()
            val cached = (result as SourceFetchResult).source
            assertArrayEquals(bytes, cached.source().readByteArray())
            cached.close()
        }

        assertEquals(listOf("/music/a.flac"), reads)
    }

    @Test
    fun readsAgainWhenTheFileChanged() = runBlocking {
        val bytes = png()
        val file = folder.newFile("a.flac")
        val cache = DiskCache.Builder().directory(folder.newFolder("art").toOkioPath()).maxSizeBytes(1L shl 20).build()
        val source = source(mapOf(file.path to bytes))
        val loader = loader(source, cache)

        ArtworkFetcher(MireliaArt(file.path), Options(context), loader, source).fetch().let {
            (it as SourceFetchResult).source.close()
        }
        file.writeText("changed")
        ArtworkFetcher(MireliaArt(file.path), Options(context), loader, source).fetch().let {
            (it as SourceFetchResult).source.close()
        }

        assertEquals(listOf(file.path, file.path), reads)
    }

    @Test
    fun memoryKeyChangesWhenTheFileChanges() {
        val file = folder.newFile("a.flac").apply { writeText("one") }
        val before = ArtworkFetcher.Key.key(MireliaArt(file.path), Options(context))
        assertEquals(before, ArtworkFetcher.Key.key(MireliaArt(file.path), Options(context)))

        file.writeText("longer content")

        assertNotEquals(before, ArtworkFetcher.Key.key(MireliaArt(file.path), Options(context)))
    }

    @Test
    fun aFailedCacheWriteLeavesNoEditorOpen() = runBlocking {
        val bytes = png()
        val file = folder.newFile("a.flac")
        val failing = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun sink(file: Path, mustCreate: Boolean): Sink {
                // Not an IOException: only the data file of an entry is made to fail.
                if (file.name.endsWith(".1.tmp")) throw IllegalStateException("disk failure")
                return super.sink(file, mustCreate)
            }
        }
        val cache = DiskCache.Builder()
            .fileSystem(failing)
            .directory(folder.newFolder("art").toOkioPath())
            .maxSizeBytes(1L shl 20)
            .build()
        val source = source(mapOf(file.path to bytes))
        val loader = loader(source, cache)

        runCatching { ArtworkFetcher(MireliaArt(file.path), Options(context), loader, source).fetch() }

        // An editor that is still open makes this null.
        val editor = cache.openEditor(artworkCacheKey(file.path))
        assertNotNull(editor)
        editor!!.abort()
    }

    @Test
    fun fetchesRunWithinTheGivenDispatcherLimit() = runBlocking {
        val bytes = png()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val slow = ArtworkSource {
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            Thread.sleep(30)
            active.decrementAndGet()
            bytes
        }
        val factory = ArtworkFetcher.Factory(slow, Dispatchers.IO.limitedParallelism(2))
        val loader = loader(slow)

        (1..8).map { n ->
            async(Dispatchers.Default) {
                factory.create(MireliaArt("/music/$n.flac"), Options(context), loader).fetch()
                    .let { (it as SourceFetchResult).source.close() }
            }
        }.awaitAll()

        assertTrue(peak.get().toString(), peak.get() <= 2)
    }
}
