package io.github.lumi.viewer

import android.content.Intent
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridView
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowAlertDialog
import java.io.FileNotFoundException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
class BrowserTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("lumi.files", "books")

    @Test fun emptyBrowserWaitsForExplicitFolderConnection() {
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use {
            val browser = it.get()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(browser).nextStartedActivityForResult)
            browser.views().filterIsInstance<TextView>().first { it.text.toString() == "폴더 연결" }.performClick()
            val request = shadowOf(browser).nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, request.intent.action)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun navigatesTreeSkipsVideoAndOpensSelectedDocument() {
        connect()
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use {
            val browser = it.get()
            browser.awaitEntries("내 책").open("내 책")
            browser.awaitEntries("소설", "목차.pdf").open("소설")
            browser.awaitEntries("봄.txt").open("봄.txt")
            val intent = shadowOf(browser).nextStartedActivity
            assertEquals(ReaderActivity::class.java.name, intent.component?.className)
            assertEquals(DocumentsContract.buildDocumentUriUsingTree(tree, "spring"), intent.data)
            browser.onBackPressed()
            browser.awaitEntries("소설", "목차.pdf")
            browser.onBackPressed()
            browser.awaitEntries("내 책")
            assertFalse(browser.isFinishing)
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun selectedFolderReopensThenDisconnectRemovesOnlyTheLink() {
        registerBooks()
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use { controller ->
            val browser = controller.get()
            browser.views().filterIsInstance<TextView>().first { it.text == "폴더 연결" }.performClick()
            val picker = shadowOf(browser).peekNextStartedActivityForResult()
            shadowOf(browser).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(tree))
            browser.awaitEntries("소설", "목차.pdf").open("소설")
            browser.awaitEntries("봄.txt")
            controller.recreate()
            val restored = controller.get()
            restored.awaitEntries("봄.txt")
            restored.tap("새로고침")
            restored.awaitEntries("봄.txt")
            restored.views().filterIsInstance<TextView>().first { it.text == "연결한 폴더" }.performClick()
            val list = restored.awaitEntries("내 책")
            list.onItemLongClickListener!!.onItemLongClick(list, list.adapter.getView(0, null, list), 0, 0)
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            restored.awaitEntries()
            assertTrue(Library(restored).roots().isEmpty())
            assertTrue(restored.contentResolver.persistedUriPermissions.isEmpty())
        }
    }

    @Test @Config(qualifiers = "w800dp-h600dp-night-mdpi")
    fun gridAndListShareTheCurrentFolderAndSearch() {
        connect()
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use {
            val browser = it.get()
            browser.awaitEntries("내 책").open("내 책")
            browser.awaitEntries("소설", "목차.pdf")
            browser.tap("격자로 보기")
            assertTrue(browser.awaitEntries("소설", "목차.pdf").numColumns > 1)
            browser.tap("목록으로 보기")
            assertEquals(1, browser.awaitEntries("소설", "목차.pdf").numColumns)
            browser.tap("검색")
            val query = browser.views().filterIsInstance<EditText>().single()
            query.setText("목차")
            browser.awaitEntries("목차.pdf")
            query.setText("")
            browser.awaitEntries("소설", "목차.pdf")
            browser.tap("검색 닫기")
            browser.views().filterIsInstance<TextView>().first { it.text == "이름순" }.performClick()
            assertTrue(browser.views().filterIsInstance<TextView>().any { it.text == "최신순" })
        }
    }

    private fun connect() {
        registerBooks()
        Library(RuntimeEnvironment.getApplication()).connect(tree)
    }

    private fun registerBooks() {
        val app = RuntimeEnvironment.getApplication()
        val provider = Books()
        provider.attachInfo(app, ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        ShadowContentResolver.registerProviderInternal(tree.authority, provider)
    }

    private fun BrowserActivity.views(root: View = findViewById(android.R.id.content)): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    private fun BrowserActivity.tap(description: String) =
        views().first { it.contentDescription == description }.performClick()

    private fun BrowserActivity.awaitEntries(vararg expected: String): GridView {
        var actual = emptyList<String>()
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            val grid = views().filterIsInstance<GridView>().singleOrNull()
            if (grid != null) {
                actual = grid.names()
                if (actual.sorted() == expected.sorted()) return grid
            }
            Thread.sleep(10)
        }
        error("Expected ${expected.toList()}, saw $actual")
    }

    private fun GridView.names() = List(count) { (getItemAtPosition(it) as LibraryEntry).name }

    private fun GridView.open(name: String) {
        val position = names().indexOf(name)
        val row = adapter.getView(position, null, this)
        assertTrue(performItemClick(row, position, adapter.getItemId(position)))
    }

    private class Books : DocumentsProvider() {
        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(arrayOf("root_id"))
        override fun isChildDocument(parentDocumentId: String, documentId: String) =
            parentDocumentId == "books" || parentDocumentId == "fiction" && documentId == "spring"
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
            throw FileNotFoundException(documentId)

        private fun rows() = MatrixCursor(arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
        ))

        override fun queryDocument(documentId: String, projection: Array<out String>?) = rows().apply {
            addRow(arrayOf("books", "내 책", Document.MIME_TYPE_DIR, null, null))
        }

        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?,
            sortOrder: String?) = rows().apply {
            when (parentDocumentId) {
                "books" -> {
                    addRow(arrayOf("fiction", "소설", Document.MIME_TYPE_DIR, null, null))
                    addRow(arrayOf("pdf", "목차.pdf", "application/pdf", 32, 1))
                    addRow(arrayOf("video", "영화.mp4", "video/mp4", 64, 2))
                }
                "fiction" -> addRow(arrayOf("spring", "봄.txt", "text/plain", 12, 3))
            }
        }
    }
}
