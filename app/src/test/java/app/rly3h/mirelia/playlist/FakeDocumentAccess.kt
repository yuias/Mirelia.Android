package app.rly3h.mirelia.playlist

import java.io.FileNotFoundException
import java.io.IOException

/** An in-memory [DocumentAccess]. A document is readable while it is in [files]; a tree is listable while it is in [trees]. */
class FakeDocumentAccess : DocumentAccess {
    val files = mutableMapOf<String, ByteArray>()
    val names = mutableMapOf<String, String>()
    val trees = mutableMapOf<String, List<DocumentChild>>()
    val permissions = mutableSetOf<String>()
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
        trees[treeUri] ?: throw FileNotFoundException(treeUri)

    // A grant on a tree covers the documents below it.
    private fun covered(uri: String) = permissions.any { uri == it || uri.startsWith("$it/") }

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
