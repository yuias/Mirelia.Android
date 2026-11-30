package app.rly3h.mirelia.playlist

import java.io.ByteArrayOutputStream

/** Maps Storage Access Framework document URIs to filesystem paths where that is possible. */
object DocumentPaths {
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val PRIMARY_VOLUME = "primary"
    private const val HOME_VOLUME = "home"
    private val volumeId = Regex("[A-Za-z0-9-]+")

    /**
     * The filesystem directory that holds the document, or null when it cannot be known. Only the
     * external storage provider names real paths: `primary:Music/a.m3u8` is
     * `/storage/emulated/0/Music`, and `1234-ABCD:dir/a.m3u8` is `/storage/1234-ABCD/dir`. The
     * URI may be a plain document URI or a document inside a tree.
     */
    fun filesystemDirOf(documentUri: String): String? {
        val rest = documentUri.removePrefix("content://").takeIf { it != documentUri } ?: return null
        val authority = rest.substringBefore('/')
        if (authority != EXTERNAL_STORAGE_AUTHORITY) return null
        val encodedId = rest.substringAfter("/document/", "").substringBefore('/').substringBefore('?')
        if (encodedId.isEmpty()) return null

        val documentId = percentDecode(encodedId)
        val volume = documentId.substringBefore(':')
        val path = documentId.substringAfter(':', "").trim('/')
        val root = when {
            documentId.indexOf(':') < 0 || volume == HOME_VOLUME -> return null
            volume == PRIMARY_VOLUME -> "/storage/emulated/0"
            volumeId.matches(volume) -> "/storage/$volume"
            else -> return null
        }
        val dir = path.substringBeforeLast('/', "")
        return if (dir.isEmpty()) root else "$root/$dir"
    }

    // Not java.net.URLDecoder: a '+' in a URI path is a plus, not a space.
    private fun percentDecode(text: String): String {
        val bytes = ByteArrayOutputStream(text.length)
        var i = 0
        while (i < text.length) {
            val hi = if (text[i] == '%' && i + 2 < text.length) Character.digit(text[i + 1], 16) else -1
            val lo = if (hi >= 0) Character.digit(text[i + 2], 16) else -1
            if (hi >= 0 && lo >= 0) {
                bytes.write(hi * 16 + lo)
                i += 3
            } else {
                val end = if (text[i].isHighSurrogate() && i + 1 < text.length) i + 2 else i + 1
                bytes.write(text.substring(i, end).toByteArray(Charsets.UTF_8))
                i = end
            }
        }
        return bytes.toString(Charsets.UTF_8)
    }
}
