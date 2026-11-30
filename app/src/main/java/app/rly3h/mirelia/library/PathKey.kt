package app.rly3h.mirelia.library

import java.text.Normalizer
import java.util.Locale

/** Comparison keys for file paths, shared by the library index and the m3u resolver. */
object PathKey {
    /**
     * Normalizes [path] into a key that is equal for paths that differ only in Unicode
     * normalization form, separator style, repeated or trailing separators, `.`/`..`
     * segments, or letter case. Percent-decoding is left to the caller.
     *
     * A key is `/`-separated. An absolute path keeps its leading `/` (the root is `/`),
     * and `..` cannot climb above it. A relative path keeps leading `..` segments.
     */
    fun of(path: String): String = tidy(path).lowercase(Locale.ROOT)

    /** [path] normalized as [of] does, but with its letter case kept. */
    fun tidy(path: String): String {
        val unified = Normalizer.normalize(path, Normalizer.Form.NFC).replace('\\', '/')
        val absolute = unified.startsWith('/')
        val kept = ArrayList<String>()
        for (segment in unified.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> when {
                    kept.isNotEmpty() && kept.last() != ".." -> kept.removeAt(kept.lastIndex)
                    !absolute -> kept.add(segment)
                }
                else -> kept.add(segment)
            }
        }
        val joined = kept.joinToString("/")
        return if (absolute) "/$joined" else joined
    }

    /** The non-empty segments of a [key] produced by [of]. */
    fun segments(key: String): List<String> = key.split('/').filter { it.isNotEmpty() }

    /**
     * The parent directory of [path], as a normalized key (see [of]), so folders that
     * differ only in case or separator style compare equal. It is `/` for a file in the
     * root and empty for a bare relative name.
     */
    fun parentDir(path: String): String {
        val key = of(path)
        val cut = key.lastIndexOf('/')
        return when {
            cut < 0 -> ""
            cut == 0 -> "/"
            else -> key.substring(0, cut)
        }
    }
}
