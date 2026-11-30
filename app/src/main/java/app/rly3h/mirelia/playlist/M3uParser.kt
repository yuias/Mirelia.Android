package app.rly3h.mirelia.playlist

/**
 * One playable line of an m3u file.
 *
 * @property raw the trimmed entry text, not yet resolved.
 * @property title the title of a preceding `#EXTINF` line, if it had one.
 * @property durationSec the duration of a preceding `#EXTINF` line, if it was a non-negative number.
 * @property lineNumber the 1-based line of the file the entry came from.
 */
data class M3uEntry(val raw: String, val title: String?, val durationSec: Int?, val lineNumber: Int)

/** Parses the text of an `.m3u` or `.m3u8` file. The parser never throws. */
object M3uParser {
    /** Text past this many characters is ignored. */
    const val MAX_CHARS = 16 * 1024 * 1024

    /** A line longer than this is skipped (it still counts for line numbers). */
    const val MAX_LINE_CHARS = 4096

    /** Entries past this count are dropped. */
    const val MAX_ENTRIES = 100_000

    private const val EXTINF = "#EXTINF:"

    fun parse(text: String): List<M3uEntry> {
        val end = minOf(text.length, MAX_CHARS)
        val entries = ArrayList<M3uEntry>()
        var pendingTitle: String? = null
        var pendingDuration: Int? = null
        var lineNumber = 0
        var pos = if (end > 0 && text[0] == '\uFEFF') 1 else 0
        while (pos < end && entries.size < MAX_ENTRIES) {
            var lineEnd = pos
            while (lineEnd < end && text[lineEnd] != '\n' && text[lineEnd] != '\r') lineEnd++
            lineNumber++
            val start = pos
            // CRLF is one terminator; a lone CR or LF is one as well.
            pos = if (lineEnd + 1 < end && text[lineEnd] == '\r' && text[lineEnd + 1] == '\n') {
                lineEnd + 2
            } else {
                lineEnd + 1
            }
            if (lineEnd - start > MAX_LINE_CHARS) continue

            val line = text.substring(start, lineEnd).trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith('#') -> if (line.startsWith(EXTINF, ignoreCase = true)) {
                    val info = line.substring(EXTINF.length)
                    val comma = info.indexOf(',')
                    // Attributes may follow the duration ("-1 tvg-id=..."), so only the first token counts.
                    val durationToken = (if (comma < 0) info else info.substring(0, comma))
                        .trim().substringBefore(' ').substringBefore('\t')
                    pendingDuration = durationToken.toDoubleOrNull()
                        ?.takeIf { it >= 0 && it <= Int.MAX_VALUE }?.toInt()
                    pendingTitle = if (comma < 0) null else info.substring(comma + 1).trim().ifEmpty { null }
                }
                else -> {
                    entries.add(M3uEntry(line, pendingTitle, pendingDuration, lineNumber))
                    pendingTitle = null
                    pendingDuration = null
                }
            }
        }
        return entries
    }
}
