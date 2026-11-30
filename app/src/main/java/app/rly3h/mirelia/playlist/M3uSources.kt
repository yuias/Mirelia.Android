package app.rly3h.mirelia.playlist

import app.rly3h.mirelia.library.SongItem
import app.rly3h.mirelia.library.db.M3uSourceDao
import app.rly3h.mirelia.library.db.M3uSourceEntity
import app.rly3h.mirelia.library.db.TrackDao
import app.rly3h.mirelia.library.toSongItem
import app.rly3h.mirelia.settings.RootRemap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A file in a linked folder. [uri] is not stored; it is only valid while the folder stays linked. */
data class DocumentChild(val uri: String, val displayName: String)

/**
 * The part of the Storage Access Framework that [M3uSources] uses, so that the logic around it
 * runs without a device. URIs are the string form of a content URI.
 */
interface DocumentAccess {
    /** At most [limit] bytes of the document. Throws [IOException] when it cannot be read: it is gone or its permission is lost. */
    fun read(uri: String, limit: Int): ByteArray

    /** The display name of a document or tree, or null when it cannot be queried. */
    fun displayName(uri: String): String?

    /** The playlist files (`.m3u`, `.m3u8`) directly inside a tree, without folders. Throws [IOException] when the tree cannot be listed. */
    fun children(treeUri: String): List<DocumentChild>

    /** Whether the app still holds a persisted read permission for [uri]. */
    fun hasPermission(uri: String): Boolean

    /** Persists the read permission of [uri]. Throws [SecurityException] when the provider does not allow that. */
    fun takePermission(uri: String)

    fun releasePermission(uri: String)
}

/** Decodes m3u bytes in a legacy charset, guessed with [hintTld] (see `NativeTags.decodeLegacy`). */
fun interface LegacyDecoder {
    fun decode(bytes: ByteArray, hintTld: String?): String
}

/**
 * A linked source for the list. [available] is false when its permission is gone or the file or
 * folder cannot be reached; [children] holds the playlists of an available folder.
 */
data class LinkedSource(
    val id: Long,
    val uri: String,
    val isTree: Boolean,
    val displayName: String,
    val available: Boolean,
    val children: List<DocumentChild> = emptyList(),
)

/** What an import made: the new playlist, and the entries that matched no track and were left out. */
data class M3uImport(val playlistId: Long, val trackCount: Int, val unresolved: List<UnresolvedEntry>)

/**
 * m3u files and folders the user linked through the Storage Access Framework. A link keeps its
 * read permission and is read again every time it is used. Reading, listing and permissions go
 * through [access]; the charset hint and the path remaps come from the settings through
 * [hintTld] and [remaps].
 */
class M3uSources(
    private val access: DocumentAccess,
    private val legacyDecoder: LegacyDecoder,
    private val sourceDao: M3uSourceDao,
    private val trackDao: TrackDao,
    private val playlists: PlaylistRepository,
    private val remaps: suspend () -> List<RootRemap>,
    private val hintTld: suspend () -> String?,
) {
    /** Every linked source, ordered by name. */
    val sources: Flow<List<M3uSourceEntity>> = sourceDao.sources()

    suspend fun source(id: Long): M3uSourceEntity? = sourceDao.byId(id)

    /** The display name of a linked file or of a file in a linked folder, or null when it cannot be queried. */
    suspend fun displayName(uri: String): String? = withContext(Dispatchers.IO) { access.displayName(uri) }

    /**
     * Links a file or a folder and returns the id of its source; a URI that is already linked
     * keeps its source. Returns null when the permission cannot be persisted or the URI cannot
     * be queried, and then nothing is stored.
     */
    suspend fun add(uri: String, isTree: Boolean): Long? = withContext(Dispatchers.IO) {
        // The name is read under the picker's temporary grant, before a permission is taken. A
        // URI that cannot be queried then never takes a grant, and a link that already exists
        // keeps the one it has.
        val name = access.displayName(uri) ?: return@withContext null
        try {
            access.takePermission(uri)
        } catch (_: SecurityException) {
            return@withContext null
        }
        sourceDao.add(uri, isTree, name)
    }

    /** Unlinks a source and releases its permission. */
    suspend fun remove(id: Long) {
        val source = sourceDao.byId(id) ?: return
        sourceDao.delete(id)
        withContext(Dispatchers.IO) { access.releasePermission(source.uri) }
    }

    /** Checks a source and, for a folder, lists its playlists by name. This is not cached. */
    suspend fun inspect(source: M3uSourceEntity): LinkedSource = withContext(Dispatchers.IO) {
        val linked = LinkedSource(source.id, source.uri, source.isTree, source.displayName, available = false)
        if (!access.hasPermission(source.uri)) return@withContext linked
        if (source.isTree) {
            try {
                val children = access.children(source.uri)
                    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
                linked.copy(available = true, children = children)
            } catch (_: IOException) {
                linked
            }
        } else {
            linked.copy(available = access.displayName(source.uri) != null)
        }
    }

    /**
     * The text of the playlist at [uri], or null when it cannot be read. UTF-8 is used when the
     * bytes are valid UTF-8, with or without a byte order mark. Otherwise an `.m3u` file is
     * decoded as a legacy charset, and an `.m3u8` file as UTF-8 with replacement characters,
     * because that extension means UTF-8.
     *
     * No more than [MAX_BYTES] are read, before any decoding. A longer file is cut after its last
     * complete line, as the parser does with text past its own cap.
     */
    suspend fun read(uri: String): String? = withContext(Dispatchers.IO) {
        val bytes = try {
            access.read(uri, MAX_BYTES + 1)
        } catch (_: IOException) {
            return@withContext null
        }
        val complete = if (bytes.size > MAX_BYTES) bytes.cutAfterLastLine(MAX_BYTES) else bytes
        val start = if (complete.hasUtf8Bom()) UTF8_BOM_SIZE else 0
        val data = ByteBuffer.wrap(complete, start, complete.size - start)
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(data)
                .toString()
        } catch (_: CharacterCodingException) {
            if (access.displayName(uri)?.endsWith(".m3u8", ignoreCase = true) == true) {
                String(complete, start, complete.size - start, Charsets.UTF_8)
            } else {
                legacyDecoder.decode(complete.copyOfRange(start, complete.size), hintTld())
            }
        }
    }

    /** Reads the playlist at [uri] and matches it to the library, or returns null when it cannot be read. */
    suspend fun resolve(uri: String): M3uResolution? {
        val text = read(uri) ?: return null
        val index = trackDao.pathKeyIndex()
        val remaps = remaps()
        return withContext(Dispatchers.Default) {
            M3uResolver.resolve(M3uParser.parse(text), index, remaps, DocumentPaths.filesystemDirOf(uri))
        }
    }

    /** The library tracks at [paths], in that order and with repeats. A path with no track is skipped. */
    suspend fun songs(paths: List<String>): List<SongItem> {
        val byPath = trackDao.byPaths(paths.distinct()).associateBy { it.path }
        return paths.mapNotNull { byPath[it]?.toSongItem() }
    }

    /**
     * Reads the playlist at [uri] and creates an internal playlist named [name] from the entries
     * that matched a track. Unmatched entries are returned, not stored. Returns null when the
     * playlist cannot be read.
     */
    suspend fun import(uri: String, name: String): M3uImport? {
        val resolution = resolve(uri) ?: return null
        val idByPath = trackDao.byPaths(resolution.resolved.distinct()).associate { it.path to it.id }
        val trackIds = resolution.resolved.mapNotNull { idByPath[it] }
        val id = playlists.create(name, trackIds)
        return M3uImport(id, trackIds.size, resolution.unresolved)
    }

    companion object {
        /**
         * The most bytes of a playlist file that are read. Decoding never yields more characters
         * than bytes, so this also keeps the text within the parser's [M3uParser.MAX_CHARS].
         */
        const val MAX_BYTES = M3uParser.MAX_CHARS

        private const val UTF8_BOM_SIZE = 3

        private fun ByteArray.hasUtf8Bom() =
            size >= UTF8_BOM_SIZE && this[0] == 0xEF.toByte() && this[1] == 0xBB.toByte() && this[2] == 0xBF.toByte()

        // Only the line break is looked for: it never occurs inside a multi-byte character of
        // UTF-8, Shift_JIS, GBK, Big5 or EUC-KR, so the cut cannot split one.
        private fun ByteArray.cutAfterLastLine(limit: Int): ByteArray {
            var end = limit
            while (end > 0 && this[end - 1] != '\n'.code.toByte() && this[end - 1] != '\r'.code.toByte()) end--
            return copyOf(end)
        }
    }
}

internal fun String.hasM3uExtension() = endsWith(".m3u", ignoreCase = true) || endsWith(".m3u8", ignoreCase = true)

/** The name of a playlist file without its `.m3u` or `.m3u8` extension; the whole name if nothing is left. */
fun playlistNameOf(fileName: String): String {
    val base = when {
        fileName.endsWith(".m3u8", ignoreCase = true) -> fileName.dropLast(".m3u8".length)
        fileName.endsWith(".m3u", ignoreCase = true) -> fileName.dropLast(".m3u".length)
        else -> fileName
    }
    return base.ifBlank { fileName }
}
