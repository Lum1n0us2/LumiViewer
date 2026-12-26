package io.github.lumi.viewer

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Column
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkedSearchTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun search(query: String = "그림", signal: CancellationSignal = CancellationSignal()) =
        searchStorage(app, linked = true, query = query, newest = false, signal = signal)

    private fun provider(name: String = "lumi.search") = TreeProvider(name).also {
        it.attachInfo(app, ProviderInfo().apply { authority = name })
        ShadowContentResolver.registerProviderInternal(name, it)
    }

    private fun TreeProvider.link(id: String) =
        Library(app).connect(DocumentsContract.buildTreeDocumentUri(source, id))

    @Test fun displayPathsMatchAcrossProvidersWithIdenticalOpaqueIds() {
        fun tree(source: String, filename: String): LibraryEntry {
            val tree = provider(source)
            tree.folders["volume:A/1"] = listOf("opaque+id" to "연재", "other" to "그림.png")
            tree.folders["opaque+id"] = listOf("4/7?#" to "1권")
            tree.folders["4/7?#"] = listOf("leaf/%2F+" to filename)
            return tree.link("volume:A/1")
        }
        val first = tree("lumi.one", "그림10.png")
        val second = tree("lumi.two", "그림2.png")
        val result = search("연재/1권/그림")
        assertFalse(result.incomplete)
        assertEquals(listOf("그림2.png", "그림10.png"), result.entries.map { it.name })
        for ((root, item) in listOf(second, first).zip(result.entries)) {
            fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(root.uri, id)
            assertEquals(uri("leaf/%2F+"), item.uri)
            assertEquals(listOf(root, LibraryEntry(uri("opaque+id"), "연재", true),
                LibraryEntry(uri("4/7?#"), "1권", true)), result.parents[item.uri])
        }
    }

    @Test fun overlappingGrantsAndCyclesVisitEachFolderAndReturnEachFileOnce() {
        val tree = provider()
        for (id in listOf("A", "B")) {
            tree.folders[id] = listOf("shared" to "모음", "cover" to "그림1.png")
            tree.link(id)
        }
        tree.folders["shared"] = listOf("A" to "처음", "shared" to "모음", "page" to "그림2.png")
        val result = search()
        assertFalse(result.incomplete)
        assertEquals(listOf("cover", "page"), result.entries.map { DocumentsContract.getDocumentId(it.uri) })
        assertEquals(setOf("A", "B", "shared"), tree.visited)
    }

    @Test fun revokedGrantDoesNotHideOtherRoots() {
        val tree = provider()
        tree.folders["A"] = listOf("lost" to "그림1.png")
        tree.folders["B"] = listOf("kept" to "그림2.png")
        val revoked = tree.link("A")
        val available = tree.link("B")
        app.contentResolver.releasePersistableUriPermission(revoked.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val result = search()
        assertTrue(result.incomplete)
        assertEquals("그림2.png", result.entries.single().name)
        assertEquals(listOf(available), result.parents[result.entries.single().uri])
        assertEquals(setOf("B"), tree.visited)
    }

    @Test fun cancellationPropagatesBeforeAndDuringAProviderQuery() {
        val tree = provider()
        tree.folders["root"] = listOf("page" to "그림.png")
        tree.link("root")
        val cancelled = CancellationSignal().apply { cancel() }
        assertThrows(OperationCanceledException::class.java) { search(signal = cancelled) }
        assertTrue(tree.visited.isEmpty())
        val active = CancellationSignal()
        tree.onRead = {
            assertSame(active, it)
            active.cancel()
        }
        assertThrows(OperationCanceledException::class.java) { search(signal = active) }
        assertEquals(setOf("root"), tree.visited)
    }

    private class TreeProvider(val source: String) : ContentProvider() {
        val folders = mutableMapOf<String, List<Pair<String, String>>>()
        val visited = mutableSetOf<String>()
        var onRead: (CancellationSignal?) -> Unit = {}

        override fun onCreate() = true
        override fun getType(uri: Uri): String = error("No per-file lookups")

        override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?,
            cancellationSignal: CancellationSignal?): MatrixCursor {
            if (uri.lastPathSegment == "children") onRead(cancellationSignal)
            return query(uri, projection, null, null, null)
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
            val id = DocumentsContract.getDocumentId(uri)
            val rows = MatrixCursor(arrayOf(Column.COLUMN_DOCUMENT_ID, Column.COLUMN_DISPLAY_NAME, Column.COLUMN_MIME_TYPE))
            if (uri.lastPathSegment != "children") {
                rows.addRow(arrayOf(id, "서재", Column.MIME_TYPE_DIR))
            } else {
                assertTrue("Repeated lookup of $source/$id", visited.add(id))
                for ((child, label) in folders.getValue(id)) {
                    rows.addRow(arrayOf(child, label, if (child in folders) Column.MIME_TYPE_DIR else "image/png"))
                }
            }
            return rows
        }

        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }
}
