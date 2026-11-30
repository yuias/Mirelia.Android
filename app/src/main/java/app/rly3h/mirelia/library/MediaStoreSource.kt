package app.rly3h.mirelia.library

import android.content.ContentResolver
import android.database.Cursor
import android.provider.MediaStore
import java.util.Locale

/**
 * One audio file as MediaStore reports it. [title] is MediaStore's own title, used only as a
 * display fallback until the library has read the file's tags.
 */
data class DiscoveredFile(
    val mediaStoreId: Long,
    val path: String,
    val mtimeSec: Long,
    val sizeBytes: Long,
    val durationMs: Long,
    val title: String? = null,
)

/** Reads the audio files MediaStore indexes. Queries block, so call them off the main thread. */
class MediaStoreSource(private val resolver: ContentResolver) {
    /** Every audio file, or null when MediaStore returns no cursor; that is no answer, not an empty library. */
    fun queryAll(): List<DiscoveredFile>? =
        resolver.query(COLLECTION, PROJECTION, BASE_SELECTION, null, null)?.use(::readFiles)

    /** The files whose path is exactly one of [paths]; unknown paths are absent from the result. */
    fun findByPaths(paths: Collection<String>): List<DiscoveredFile> =
        paths.distinct().chunked(PATH_CHUNK).flatMap { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            val selection = "$BASE_SELECTION AND ${MediaStore.Audio.Media.DATA} IN ($placeholders)"
            resolver.query(COLLECTION, PROJECTION, selection, chunk.toTypedArray(), null)
                ?.use(::readFiles).orEmpty()
        }

    companion object {
        private val COLLECTION = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        private const val BASE_SELECTION = "${MediaStore.Audio.Media.IS_MUSIC} != 0"

        // SQLite allows 999 bound variables per statement by default.
        private const val PATH_CHUNK = 500

        private val PROJECTION = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TITLE,
        )

        private val SUPPORTED_EXTENSIONS = setOf("mp3", "m4a", "mp4", "aac", "flac", "wav")

        /** Whether the file name's extension is one the engine plays, ignoring case. */
        fun hasSupportedExtension(path: String): Boolean {
            val name = path.substringAfterLast('/')
            val dot = name.lastIndexOf('.')
            return dot >= 0 && name.substring(dot + 1).lowercase(Locale.ROOT) in SUPPORTED_EXTENSIONS
        }

        /**
         * Reads every row of a cursor over [PROJECTION]-style columns (looked up by name) and
         * drops rows without a path or with an unsupported extension. A missing title column
         * gives a null title.
         */
        fun readFiles(cursor: Cursor): List<DiscoveredFile> {
            val id = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val data = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val modified = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val size = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val duration = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val title = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val files = ArrayList<DiscoveredFile>(cursor.count)
            while (cursor.moveToNext()) {
                val path = cursor.getString(data)
                if (path.isNullOrEmpty() || !hasSupportedExtension(path)) continue
                files += DiscoveredFile(
                    mediaStoreId = cursor.getLong(id),
                    path = path,
                    mtimeSec = cursor.getLong(modified),
                    sizeBytes = cursor.getLong(size),
                    durationMs = cursor.getLong(duration),
                    title = if (title >= 0) cursor.getString(title) else null,
                )
            }
            return files
        }
    }
}
