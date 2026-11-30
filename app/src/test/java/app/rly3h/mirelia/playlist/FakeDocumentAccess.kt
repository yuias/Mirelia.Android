package app.rly3h.mirelia.playlist

import java.io.FileNotFoundException
import java.io.IOException

/** An in-memory [DocumentAccess]. A document is readable while it is in [files]; a tree is listable while it is in [trees], with its playlist files only. */
class FakeDocumentAccess : DocumentAccess {
    val files = mutableMapOf<String, ByteArray>()
    val names = mutableMapOf<String, String>()
    val trees = mutableMapOf<String, List<DocumentChild>>()
    val permissions = mutableSetOf<String>()

    /** Documents the picker has just handed out; readable, but not yet persisted in [permissions]. */
    val temporaryGrants = mutableSetOf<String>()
    val released = mutableListOf<String>()
    var refusePersisting = false
    var lastReadLimit = -1

    fun addFile(uri: String, name: String, content: ByteArray) {
        files[uri] = content
        names[uri] = name
        permissions += uri
    }

    override fun read(uri: String, limit: Int): ByteArray {
        lastReadLimit = limit
        if (!covered(uri)) throw IOException("Permission lost for $uri")
        val bytes = files[uri] ?: throw FileNotFoundException(uri)
        return bytes.copyOf(minOf(limit, bytes.size))
    }

    override fun displayName(uri: String): String? =
        if (covered(uri) && (uri in files || uri in trees)) names[uri] else null

    override fun children(treeUri: String): List<DocumentChild> =
        trees[treeUri]?.filter { it.displayName.hasM3uExtension() } ?: throw FileNotFoundException(treeUri)

    // A grant on a tree covers the documents below it.
    private fun covered(uri: String) = (permissions + temporaryGrants).any { uri == it || uri.startsWith("$it/") }

    override fun hasPermission(uri: String) = uri in permissions

    override fun takePermission(uri: String) {
        if (refusePersisting) throw SecurityException("No persistable permission")
        permissions += uri
    }

    override fun releasePermission(uri: String) {
        permissions -= uri
        released += uri
    }
}
