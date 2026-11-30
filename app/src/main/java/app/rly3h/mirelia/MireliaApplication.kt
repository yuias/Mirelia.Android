package app.rly3h.mirelia

import android.app.Application
import app.rly3h.mirelia.library.ArtworkFetcher
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import okio.Path.Companion.toOkioPath

class MireliaApplication : Application(), SingletonImageLoader.Factory {
    val graph: AppGraph by lazy { AppGraph(this) }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(ArtworkFetcher.Key)
            add(ArtworkFetcher.Factory(graph.artworkSource))
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("artwork").toOkioPath())
                .maxSizeBytes(DISK_CACHE_BYTES)
                .build()
        }
        .build()

    private companion object {
        const val DISK_CACHE_BYTES = 128L * 1024 * 1024
    }
}
