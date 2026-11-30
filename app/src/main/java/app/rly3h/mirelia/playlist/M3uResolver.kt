package app.rly3h.mirelia.playlist

import app.rly3h.mirelia.library.PathKey
import app.rly3h.mirelia.settings.RootRemap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** An entry that matched nothing in the library. */
data class UnresolvedEntry(val lineNumber: Int, val raw: String)

/** [resolved] holds library paths in playlist order (duplicates kept). */
data class M3uResolution(val resolved: List<String>, val unresolved: List<UnresolvedEntry>)

/**
 * Maps m3u entries onto library tracks. Resolution is only ever a lookup in the library index,
 * so an entry can never yield a path that is not a library path, and no file is accessed.
 */
object M3uResolver {
    private const val MAX_TAIL_SEGMENTS = 4
    private val urlScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]+://")

    /**
     * @param index library `PathKey` to path (see `TrackDao.pathKeyIndex`).
     * @param baseDir directory of the playlist file in the filesystem, when known.
     */
    fun resolve(
        entries: List<M3uEntry>,
        index: Map<String, String>,
        remaps: List<RootRemap>,
        baseDir: String?,
    ): M3uResolution {
        val remapKeys = remapKeys(remaps)
        val base = baseDir?.takeIf { it.isNotBlank() }
        val tailIndex by lazy { buildTailIndex(index) }

        val resolved = ArrayList<String>()
        val unresolved = ArrayList<UnresolvedEntry>()
        for (entry in entries) {
            val path = resolveEntry(entry.raw, index, remapKeys, base) { tailIndex }
            if (path != null) resolved.add(path) else unresolved.add(UnresolvedEntry(entry.lineNumber, entry.raw))
        }
        return M3uResolution(resolved, unresolved)
    }

    /**
     * The remap step of [resolve]: [path] with the longest matching remap root replaced by its
     * target, or null when no root contains it. Separators, `.`/`..` segments and the Unicode
     * form are normalized as in [PathKey.tidy]; the case of what follows the root is kept.
     */
    fun remap(path: String, remaps: List<RootRemap>): String? = remapPath(path, remapKeys(remaps))

    /** The roots as `PathKey`s with their targets, longest root first. */
    private fun remapKeys(remaps: List<RootRemap>): List<Pair<String, String>> = remaps
        .map { PathKey.of(it.from).trimEnd('/') to it.to }
        .filter { it.first.isNotEmpty() }
        .sortedByDescending { it.first.length }

    private fun remapPath(path: String, remapKeys: List<Pair<String, String>>): String? {
        val key = PathKey.of(path)
        val (from, to) = remapKeys.firstOrNull { (from, _) -> key == from || key.startsWith("$from/") } ?: return null
        val rest = PathKey.segments(PathKey.tidy(path)).drop(PathKey.segments(from).size).joinToString("/")
        val root = to.trimEnd('/', '\\')
        return if (rest.isEmpty()) root else "$root/$rest"
    }

    private fun resolveEntry(
        raw: String,
        index: Map<String, String>,
        remapKeys: List<Pair<String, String>>,
        baseDir: String?,
        tailIndex: () -> List<Map<String, String?>>,
    ): String? {
        val candidates: List<String>
        if (raw.startsWith("file:", ignoreCase = true)) {
            candidates = listOfNotNull(fileUrlPath(raw)?.let(::percentDecode))
        } else if (urlScheme.containsMatchIn(raw)) {
            return null
        } else {
            candidates = listOfNotNull(raw, if ('%' in raw) percentDecode(raw) else null).distinct()
        }

        for (candidate in candidates) {
            if (isAbsolute(candidate)) {
                val hit = remapPath(candidate, remapKeys)?.let { index[PathKey.of(it)] } ?: index[PathKey.of(candidate)]
                if (hit != null) return hit
            }
        }
        if (baseDir != null) {
            for (candidate in candidates) {
                if (isAbsolute(candidate)) continue
                index[PathKey.of("$baseDir/$candidate")]?.let { return it }
            }
        }
        for (candidate in candidates) {
            val segments = PathKey.segments(PathKey.of(candidate))
            for (k in minOf(MAX_TAIL_SEGMENTS, segments.size) downTo 2) {
                val tailKey = segments.takeLast(k).joinToString("/")
                val byTail = tailIndex()[k - 2]
                if (!byTail.containsKey(tailKey)) continue
                // A longer tail is more specific; a shorter one can only be more ambiguous.
                byTail[tailKey]?.let { return it }
                break
            }
        }
        return null
    }

    /** For each tail length from 2 to 4, tail key to path, or null when several tracks share it. */
    private fun buildTailIndex(index: Map<String, String>): List<Map<String, String?>> {
        val tails = List(MAX_TAIL_SEGMENTS - 1) { HashMap<String, String?>() }
        for ((key, path) in index) {
            val segments = PathKey.segments(key)
            for (k in 2..minOf(MAX_TAIL_SEGMENTS, segments.size)) {
                val tailKey = segments.takeLast(k).joinToString("/")
                val map = tails[k - 2]
                map[tailKey] = if (map.containsKey(tailKey)) null else path
            }
        }
        return tails
    }

    private fun isAbsolute(path: String): Boolean =
        path.startsWith('/') || path.startsWith('\\') ||
            (path.length >= 2 && path[1] == ':' && path[0].isAsciiLetter())

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

    /** The still percent-encoded path of a `file:` URL, or null when it names no path. */
    private fun fileUrlPath(url: String): String? {
        var rest = url.substring("file:".length)
        if (rest.startsWith("//")) {
            rest = rest.substring(2)
            if (!rest.startsWith('/')) {
                val slash = rest.indexOf('/')
                val host = if (slash < 0) rest else rest.substring(0, slash)
                val path = if (slash < 0) "" else rest.substring(slash)
                // A real host is a network share (UNC); "localhost" and an empty host mean this machine.
                rest = if (host.equals("localhost", ignoreCase = true)) path else "//$host$path"
            }
        }
        // A URL writes a drive path with a leading slash before the drive letter.
        if (rest.length >= 3 && rest[0] == '/' && rest[2] == ':' && rest[1].isAsciiLetter()) rest = rest.substring(1)
        return rest.ifEmpty { null }
    }

    /** Decodes `%XX` as UTF-8. Malformed escapes stay literal; invalid UTF-8 returns the input unchanged. */
    private fun percentDecode(text: String): String {
        if ('%' !in text) return text
        val bytes = ByteArrayOutputStream(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val hi = if (c == '%' && i + 2 < text.length) Character.digit(text[i + 1], 16) else -1
            val lo = if (hi >= 0) Character.digit(text[i + 2], 16) else -1
            if (hi >= 0 && lo >= 0) {
                bytes.write(hi * 16 + lo)
                i += 3
            } else {
                val end = if (c.isHighSurrogate() && i + 1 < text.length) i + 2 else i + 1
                bytes.write(text.substring(i, end).toByteArray(Charsets.UTF_8))
                i = end
            }
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray()))
                .toString()
        } catch (_: CharacterCodingException) {
            text
        }
    }
}
