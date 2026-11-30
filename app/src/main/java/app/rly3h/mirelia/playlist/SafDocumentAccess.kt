package app.rly3h.mirelia.playlist

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileNotFoundException
import java.io.IOException

/**
 * [DocumentAccess] over the content resolver. This class is the trust boundary to document
 * providers, which run in other apps: whatever runtime exception one delivers across binder
 * (not only a lost permission or a bad URI) is reported as unreadable instead of reaching callers.
 */
class SafDocumentAccess(private val context: Context) : DocumentAccess {
    private val resolver: ContentResolver get() = context.contentResolver

    override fun read(uri: String, limit: Int): ByteArray = ioFailures {
        val stream = resolver.openInputStream(Uri.parse(uri)) ?: throw FileNotFoundException(uri)
        stream.use { it.readNBytes(limit) }
    }

    override fun displayName(uri: String): String? = try {
        val parsed = Uri.parse(uri)
        // A tree URI alone names the folder; a document URI inside a tree names the document.
        val document = if (DocumentsContract.isTreeUri(parsed) && !DocumentsContract.isDocumentUri(context, parsed)) {
            DocumentsContract.buildDocumentUriUsingTree(parsed, DocumentsContract.getTreeDocumentId(parsed))
        } else {
            parsed
        }
        resolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: RuntimeException) {
        null
    }

    override fun children(treeUri: String): List<DocumentChild> = ioFailures {
        val tree = Uri.parse(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val cursor = resolver.query(childrenUri, columns, null, null, null) ?: throw FileNotFoundException(treeUri)
        cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val name = it.getString(1) ?: continue
                    if (!name.hasM3uExtension() || it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    add(DocumentChild(DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)).toString(), name))
                }
            }
        }
    }

    override fun hasPermission(uri: String): Boolean =
        resolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() == uri }

    override fun takePermission(uri: String) =
        resolver.takePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)

    override fun releasePermission(uri: String) {
        try {
            resolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // The grant is already gone (revoked, or the provider was removed); nothing is left to release.
        }
    }

    // A revoked grant is a SecurityException and a malformed URI an IllegalArgumentException;
    // any other runtime exception is a provider failing in its own way.
    private inline fun <T> ioFailures(block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw IOException("Permission lost", e)
    } catch (e: IllegalArgumentException) {
        throw IOException("Invalid document", e)
    } catch (e: RuntimeException) {
        throw IOException("Document provider failed", e)
    }
}
