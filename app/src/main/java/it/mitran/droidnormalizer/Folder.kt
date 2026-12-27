package it.mitran.droidnormalizer

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

data class Mp3(val uri: Uri, val name: String, val path: String, val size: Long)

object Folder {
    private val columns = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
    )

    fun name(tree: Uri): String =
        DocumentsContract.getTreeDocumentId(tree).substringAfter(':').ifEmpty { "Memoria internă" }

    /** All .mp3 files in the picked folder, sorted by path. Throws if the folder cannot be read. */
    fun list(cr: ContentResolver, tree: Uri, recursive: Boolean): List<Mp3> {
        val found = mutableListOf<Mp3>()
        val pending = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree) to ""))
        while (pending.isNotEmpty()) {
            val (dir, prefix) = pending.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir)
            val cursor = cr.query(children, columns, null, null, null)
                ?: throw java.io.IOException("Folderul nu poate fi citit")
            cursor.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == Document.MIME_TYPE_DIR) {
                        if (recursive && !name.startsWith(".")) pending += id to "$prefix$name/"
                    } else if (name.endsWith(".mp3", ignoreCase = true) && !name.startsWith("._")) {
                        found += Mp3(
                            DocumentsContract.buildDocumentUriUsingTree(tree, id),
                            name, prefix + name, if (c.isNull(3)) 0 else c.getLong(3),
                        )
                    }
                }
            }
        }
        return found.sortedBy { it.path.lowercase() }
    }
}
