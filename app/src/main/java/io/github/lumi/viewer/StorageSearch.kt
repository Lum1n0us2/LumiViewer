package io.github.lumi.viewer

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.DocumentsContract

internal data class SearchResults(
    val entries: List<LibraryEntry>,
    val parents: Map<Uri, List<LibraryEntry>>,
    val incomplete: Boolean
)

// A document can be reachable through more than one tree grant. Its ID is opaque.
private fun Uri.documentKey(): Pair<String?, String> = authority to
    if (pathSegments.size == 2) DocumentsContract.getTreeDocumentId(this)
    else DocumentsContract.getDocumentId(this)

internal fun searchStorage(
    context: Context,
    linked: Boolean,
    query: String,
    newest: Boolean,
    signal: CancellationSignal,
    preview: (SearchResults) -> Unit = {}
): SearchResults {
    signal.throwIfCanceled()
    val library = Library(context)
    val volumes = if (linked) emptyMap() else SharedStorage.searchVolumes(context).associateBy { it.entry.uri.authority }
    val roots = if (linked) library.roots() else volumes.values.map { it.entry }
    val pending = ArrayDeque<List<LibraryEntry>>()
    roots.forEach { pending.addLast(listOf(it)) }
    val visited = mutableSetOf<Pair<String?, String>>()
    val found = mutableSetOf<Pair<String?, String>>()
    val entries = mutableListOf<LibraryEntry>()
    val parents = mutableMapOf<Uri, List<LibraryEntry>>()
    var incomplete = false
    val previewTime = SystemClock.uptimeMillis() + 350
    var previewSent = false

    fun add(entry: LibraryEntry, parent: List<LibraryEntry>) {
        if (linked && !found.add(entry.uri.documentKey())) return
        entries.add(entry)
        parents[entry.uri] = parent
    }

    // Give slow searches an early, bounded snapshot without repeatedly rebuilding the list.
    fun previewIfReady() {
        if (previewSent || entries.isEmpty() || SystemClock.uptimeMillis() < previewTime) return
        previewSent = true
        val first = sortedEntries(entries.take(100), newest, signal)
        preview(SearchResults(first, first.associate { it.uri to parents.getValue(it.uri) }, incomplete))
    }

    while (pending.isNotEmpty()) {
        signal.throwIfCanceled()
        val path = pending.removeFirst()
        val folder = path.last().uri
        val key = if (linked) folder.documentKey() else null
        if (key != null && !visited.add(key)) continue
        val prefix = if ('/' in query) path.joinToString("/", postfix = "/") { it.name } else null
        fun matches(name: String) = (if (prefix == null) name else prefix + name).contains(query, ignoreCase = true)
        fun visit(child: LibraryEntry) {
            if (child.isFolder) {
                if (linked && child.uri.documentKey() in visited) return
                pending.addLast(path + child)
                if (!matches(child.name)) return
            }
            add(child, path)
            previewIfReady()
        }
        try {
            if (linked) {
                library.forEachChild(folder, signal, accept = { name, _, directory ->
                    directory || matches(name)
                }, visit = ::visit)
                if (path.size == 1 && path.first().name.contains(query, ignoreCase = true)) {
                    add(path.first(), emptyList())
                }
            } else {
                volumes.getValue(folder.authority).forEachChild(folder, signal, ::matches, ::visit)
            }
        } catch (_: Exception) {
            signal.throwIfCanceled()
            // An unmounted card or a revoked grant must not hide results in other trees.
            if (key != null) visited.remove(key)
            incomplete = true
        }
        previewIfReady()
    }
    signal.throwIfCanceled()
    return SearchResults(sortedEntries(entries, newest, signal), parents, incomplete)
}
