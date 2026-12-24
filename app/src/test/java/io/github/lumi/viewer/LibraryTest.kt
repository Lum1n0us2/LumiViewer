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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val library by lazy { Library(app) }
    private val authority = "lumi.library"
    private val root = DocumentsContract.buildTreeDocumentUri(authority, "volume:A/1")
    private val provider = Provider()

    @Before fun setUp() {
        provider.attachInfo(app, ProviderInfo().apply { authority = this@LibraryTest.authority })
        ShadowContentResolver.registerProviderInternal(authority, provider)
    }

    @Test fun savesOnlyOneReadGrantAndCanForgetRevokedRoot() {
        library.connect(root)
        val entry = library.connect(root)
        assertEquals(root, entry.uri)
        assertEquals("서재", entry.name)
        val grant = app.contentResolver.persistedUriPermissions.single()
        assertTrue(grant.isReadPermission)
        assertFalse(grant.isWritePermission)
        app.contentResolver.releasePersistableUriPermission(root, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(listOf(entry), Library(app).roots())
        assertThrows(OpenError::class.java) { library.list(root) }
        library.disconnect(root)
        assertTrue(Library(app).roots().isEmpty())
    }

    @Test fun rejectsNonTreeAndInaccessibleRootsWithoutLeavingAGrant() {
        val doc = DocumentsContract.buildDocumentUri(authority, "volume:A/1")
        assertThrows(OpenError::class.java) { library.connect(doc) }
        provider.denied = true
        assertThrows(OpenError::class.java) { library.connect(root) }
        assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
        assertTrue(library.roots().isEmpty())
    }

    @Test fun filtersAndSortsOneQueryThenUsesOpaqueChildId() {
        library.connect(root)
        provider.queries.clear()
        val entries = library.list(root)
        assertEquals(listOf("폴더", "2.JPEG", "10.txt", "책"), entries.map { it.name })
        assertEquals(listOf(null, "jpeg", "txt", "epub"), entries.map { it.format })
        assertEquals(33L, entries[1].size)
        assertEquals(null, entries.last().size)
        assertEquals(listOf("폴더", "10.txt", "2.JPEG", "책"),
            sortedEntries(entries, true).map { it.name })
        assertEquals(listOf(DocumentsContract.buildChildDocumentsUriUsingTree(root, "volume:A/1")),
            provider.queries)
        val folder = entries.first()
        assertTrue(folder.isFolder)
        assertEquals(DocumentsContract.buildDocumentUriUsingTree(root, "nested+id"), folder.uri)
        assertTrue(library.list(folder.uri).isEmpty())
        assertEquals(DocumentsContract.buildChildDocumentsUriUsingTree(root, "nested+id"),
            provider.queries.last())
    }

    @Test fun coverScanKeepsFourNaturalFirstImagesFromOneDirectChildrenQuery() {
        library.connect(root)
        provider.queries.clear()
        val folder = DocumentsContract.buildDocumentUriUsingTree(root, "nested+id")
        provider.children = Children().apply {
            addRow(arrayOf("hidden", ".cover.jpg", "image/jpeg", null, 10L))
            addRow(arrayOf("deeper", "0.jpg", Column.MIME_TYPE_DIR, null, null))
            addRow(arrayOf("other", "0.pdf", "application/pdf", null, 23L))
            addRow(arrayOf("late", "20.webp", "image/webp", null, 42L))
            addRow(arrayOf("ten", "10.gif", "image/gif", null, 18L))
            addRow(arrayOf("later", "100.png", "image/png", null, 44L))
            addRow(arrayOf("three", "3.JPEG", "image/jpeg", null, 12L))
            addRow(arrayOf("two", "2.jpg", "image/jpeg", null, 9L))
            addRow(arrayOf("first/+id", "1", "image/png", 90L, 16L))
        }
        val signal = CancellationSignal()
        val images = library.coverImages(folder, signal)
        assertSame(signal, provider.querySignal)
        assertEquals(listOf(DocumentsContract.buildChildDocumentsUriUsingTree(root, "nested+id")),
            provider.queries)
        assertEquals(listOf("1", "2.jpg", "3.JPEG", "10.gif"), images.map { it.name })
        assertEquals(LibraryEntry(DocumentsContract.buildDocumentUriUsingTree(root, "first/+id"),
            "1", false, 16L, 90L, "png"), images.first())
    }

    @Test fun coverScanRequiresAnActiveGrantAndSkipsCancelledRequests() {
        library.connect(root)
        provider.queries.clear()
        val cancelled = CancellationSignal().apply { cancel() }
        assertThrows(OperationCanceledException::class.java) { library.coverImages(root, cancelled) }
        app.contentResolver.releasePersistableUriPermission(root, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertThrows(OpenError::class.java) { library.coverImages(root, CancellationSignal()) }
        assertTrue(provider.queries.isEmpty())
    }

    @Test fun cancellingDuringTheCoverScanClosesTheCursorWithoutVisitingRemainingRows() {
        library.connect(root)
        val signal = CancellationSignal()
        val rows = object : Children() {
            override fun onMove(oldPosition: Int, newPosition: Int): Boolean {
                if (newPosition == 1) signal.cancel()
                check(newPosition < 2)
                return true
            }
        }
        repeat(10) { rows.addRow(arrayOf("id$it", "$it.jpg", "image/jpeg", null, 33L)) }
        provider.children = rows
        assertThrows(OperationCanceledException::class.java) { library.coverImages(root, signal) }
        assertTrue(rows.isClosed)
    }

    @Test fun disconnectMatchesTreeAndAuthorityExactly() {
        val sibling = DocumentsContract.buildTreeDocumentUri(authority, "volume:A/10")
        val other = DocumentsContract.buildTreeDocumentUri("other", "volume:A/1")
        library.connect(root)
        library.connect(sibling)
        val history = History(app)
        fun page(tree: Uri) = DocumentsContract.buildDocumentUriUsingTree(tree, "opaque")
        val separate = DocumentsContract.buildDocumentUri(authority, "opaque")
        for (uri in listOf(page(root), page(sibling), page(other), separate)) {
            history.remember(Recent(uri, "page.txt", "txt", 0, 1, 0f))
        }
        library.disconnect(root)
        assertEquals(listOf(separate, page(other), page(sibling)), history.list().map { it.uri })
        assertEquals(sibling, library.roots().single().uri)
        assertEquals(sibling, app.contentResolver.persistedUriPermissions.single().uri)
    }

    @Test fun clearingOneRecentKeepsTheParentGrant() {
        library.connect(root)
        val history = History(app)
        val page = DocumentsContract.buildDocumentUriUsingTree(root, "opaque")
        history.remember(Recent(page, "page.txt", "txt", 0, 1, 0f))
        history.remove(page)
        assertTrue(history.list().isEmpty())
        assertEquals(root, app.contentResolver.persistedUriPermissions.single().uri)
        assertTrue(library.list(root).isNotEmpty())
    }

    private open class Children : MatrixCursor(arrayOf(
        Column.COLUMN_DOCUMENT_ID, Column.COLUMN_DISPLAY_NAME, Column.COLUMN_MIME_TYPE,
        Column.COLUMN_LAST_MODIFIED, Column.COLUMN_SIZE
    ))

    private class Provider : ContentProvider() {
        var denied = false
        var children: Children? = null
        var querySignal: CancellationSignal? = null
        val queries = mutableListOf<Uri>()
        override fun onCreate() = true
        override fun getType(uri: Uri): String = error("No per-file queries")
        override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?,
            cancellationSignal: CancellationSignal?): MatrixCursor {
            querySignal = cancellationSignal
            return query(uri, projection, null, null, null)
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
            if (denied) throw SecurityException()
            queries += uri
            if (uri.lastPathSegment != "children") {
                return MatrixCursor(arrayOf(Column.COLUMN_MIME_TYPE, Column.COLUMN_DISPLAY_NAME)).apply {
                    addRow(arrayOf(Column.MIME_TYPE_DIR, "서재"))
                }
            }
            return children ?: Children().apply {
                if (DocumentsContract.getDocumentId(uri) != "nested+id") {
                    addRow(arrayOf("a", "10.txt", "text/plain", 100L, 22L))
                    addRow(arrayOf("b", "2.JPEG", "image/jpeg", 90L, 33L))
                    addRow(arrayOf("c", "책", "application/epub+zip", null, null))
                    addRow(arrayOf("d", "trailer.mp4", "video/mp4", 200L, 99L))
                    addRow(arrayOf("nested+id", "폴더", Column.MIME_TYPE_DIR, null, null))
                }
            }
        }
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?) = 0
    }
}
