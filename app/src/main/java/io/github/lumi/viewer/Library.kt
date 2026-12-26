package io.github.lumi.viewer

import android.content.Context
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Column

internal data class LibraryEntry(
    val uri: Uri,
    val name: String,
    val isFolder: Boolean,
    val size: Long? = null,
    val modified: Long? = null,
    val format: String? = null
)

internal fun sortedEntries(entries: List<LibraryEntry>, newest: Boolean, signal: CancellationSignal? = null): List<LibraryEntry> =
    entries.sortedWith { a, b ->
        signal?.throwIfCanceled()
        val folders = b.isFolder.compareTo(a.isFolder)
        val date = if (newest) compareValues(b.modified, a.modified) else 0
        when {
            folders != 0 -> folders
            date != 0 -> date
            else -> comparePaths(a.name, b.name)
        }
    }

internal class Library(private val context: Context) {
    private val resolver = context.contentResolver
    private val saved = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    // Keep the last known label even after the provider disappears or access is revoked.
    fun roots(): List<LibraryEntry> = sortedEntries(saved.all.map { (key, label) ->
        LibraryEntry(Uri.parse(key), label as String, true)
    }, newest = false)

    fun connect(uri: Uri): LibraryEntry = withAccess {
        if (!uri.isTree() || uri.pathSegments.size != 2) denied()
        val id = DocumentsContract.getTreeDocumentId(uri)
        val document = DocumentsContract.buildDocumentUriUsingTree(uri, id)
        val projection = arrayOf(Column.COLUMN_DISPLAY_NAME, Column.COLUMN_MIME_TYPE)
        val name = resolver.query(document, projection, null, null)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.text(Column.COLUMN_MIME_TYPE) != Column.MIME_TYPE_DIR) denied()
            cursor.text(Column.COLUMN_DISPLAY_NAME)?.takeIf { it.isNotBlank() }
        } ?: denied()
        resolver.takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)
        saved.edit().putString(uri.toString(), name).apply()
        LibraryEntry(uri, name, true)
    }

    fun disconnect(uri: Uri) {
        if (!saved.contains(uri.toString())) return
        try {
            resolver.releasePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Revoked grants must still be removable from the library.
        }
        saved.edit().remove(uri.toString()).apply()
        synchronized(context.settings) {
            val history = History(context)
            history.list().filter { it.uri.inTree(uri) }.forEach { history.remove(it.uri) }
        }
    }

    fun list(folder: Uri): List<LibraryEntry> {
        val entries = mutableListOf<LibraryEntry>()
        forEachChild(folder) { entries.add(it) }
        return sortedEntries(entries, newest = false)
    }

    fun coverImages(folder: Uri, signal: CancellationSignal): List<LibraryEntry> {
        val candidates = CoverCandidates()
        forEachChild(folder, signal, accept = { name, format, directory ->
            !directory && candidates.accepts(name, format)
        }) { candidates.add(it) }
        return candidates.images
    }

    internal inline fun forEachChild(
        folder: Uri,
        signal: CancellationSignal? = null,
        accept: (String, String?, Boolean) -> Boolean = { _, _, _ -> true },
        visit: (LibraryEntry) -> Unit
    ): Unit = withAccess {
        signal?.throwIfCanceled()
        if (!folder.isTree() || resolver.persistedUriPermissions.none {
                it.isReadPermission && folder.inTree(it.uri) && saved.contains(it.uri.toString())
            }) denied()
        val id = if (folder.pathSegments.size == 2) DocumentsContract.getTreeDocumentId(folder)
            else DocumentsContract.getDocumentId(folder)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, id)
        val projection = arrayOf(
            Column.COLUMN_DOCUMENT_ID, Column.COLUMN_DISPLAY_NAME, Column.COLUMN_MIME_TYPE,
            Column.COLUMN_SIZE, Column.COLUMN_LAST_MODIFIED
        )
        resolver.query(children, projection, null, signal)?.use { cursor ->
            if (cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)) denied()
            val docId = cursor.getColumnIndexOrThrow(Column.COLUMN_DOCUMENT_ID)
            val label = cursor.getColumnIndexOrThrow(Column.COLUMN_DISPLAY_NAME)
            val type = cursor.getColumnIndexOrThrow(Column.COLUMN_MIME_TYPE)
            val size = cursor.getColumnIndex(Column.COLUMN_SIZE)
            val modified = cursor.getColumnIndex(Column.COLUMN_LAST_MODIFIED)
            while (true) {
                signal?.throwIfCanceled()
                if (!cursor.moveToNext()) break
                val childId = cursor.getString(docId) ?: continue
                val name = cursor.getString(label)?.takeIf { it.isNotBlank() } ?: continue
                val mime = cursor.getString(type)
                val directory = mime == Column.MIME_TYPE_DIR
                val format = if (directory) null else Document.formatFor(name, mime) ?: continue
                if (!accept(name, format, directory)) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(folder, childId)
                visit(LibraryEntry(
                    uri, name, directory, if (directory) null else cursor.number(size),
                    cursor.number(modified), format
                ))
            }
        } ?: denied()
    }

    private fun Cursor.text(key: String) = getString(getColumnIndexOrThrow(key))
    private fun Cursor.number(index: Int) =
        if (index < 0 || isNull(index)) null else getLong(index).takeIf { it >= 0 }

    private fun Uri.isTree() =
        scheme == "content" && !authority.isNullOrEmpty() && DocumentsContract.isTreeUri(this)

    private fun Uri.inTree(root: Uri) = isTree() && root.isTree() && authority == root.authority &&
        DocumentsContract.getTreeDocumentId(this) == DocumentsContract.getTreeDocumentId(root)

    private fun denied(): Nothing = throw OpenError(R.string.no_access)

    private inline fun <T> withAccess(block: () -> T): T = try {
        block()
    } catch (_: SecurityException) {
        denied()
    } catch (_: IllegalArgumentException) {
        denied()
    }
}
