package com.smartcast.mobile.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Recursively scans a Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`) folder
 * for photos and videos, sorted chronologically, while taking persistable read permission.
 */
class SafFolderScanner(private val context: Context) {

    data class ScannedMedia(val uri: Uri, val lastModifiedMs: Long, val displayName: String)

    suspend fun scanTreeChronologically(treeUri: Uri): List<Uri> = withContext(Dispatchers.IO) {
        // Persist read access across screen locks and reboots
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }

        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return@withContext emptyList()

        val found = ArrayList<ScannedMedia>()
        val queue = ArrayDeque<String>()
        queue.add(rootDocId)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        var visitedDirs = 0
        while (queue.isNotEmpty() && visitedDirs < MAX_DIRS && found.size < MAX_MEDIA_ITEMS) {
            val dirId = queue.removeFirst()
            visitedDirs++
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            runCatching {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (cursor.moveToNext() && found.size < MAX_MEDIA_ITEMS) {
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                        val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else ""
                        val mime = if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) cursor.getString(mimeIdx) else ""
                        val mod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L

                        if (name.startsWith(".")) continue
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            queue.add(docId)
                        } else if (mime.startsWith("image/") || mime.startsWith("video/")) {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            found += ScannedMedia(uri = docUri, lastModifiedMs = mod, displayName = name)
                        }
                    }
                }
            }
        }

        found.sortedWith(compareBy<ScannedMedia> { it.lastModifiedMs }.thenBy { it.displayName })
            .map { it.uri }
    }

    private companion object {
        const val MAX_DIRS = 64
        const val MAX_MEDIA_ITEMS = 500
    }
}
