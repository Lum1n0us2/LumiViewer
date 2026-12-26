package io.github.lumi.viewer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridView
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowContentResolver
import java.io.FileNotFoundException
import java.util.Date
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
class BrowserTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("lumi.files", "books")
    @get:Rule val storage = TemporaryFolder()

    @Test fun accessSettingsCanBeDeclinedAndRetriedWithoutOpeningTheFolderPicker() {
        mountPrimary()
        setAccess(false)
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use { controller ->
            val browser = controller.get()
            assertNull(shadowOf(browser).nextStartedActivity)
            browser.allowAccess()
            val settings = shadowOf(browser).nextStartedActivity
            assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, settings.action)
            assertEquals("package:${browser.packageName}", settings.dataString)

            controller.pause().resume()
            assertFalse(browser.isFinishing)
            assertNull(shadowOf(browser).nextStartedActivity)
            browser.allowAccess()
            assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                shadowOf(browser).nextStartedActivity.action)
            controller.pause()
            setAccess(true)
            controller.resume()
            browser.awaitEntries("소설", "첫 장.txt")
            assertNull(shadowOf(browser).nextStartedActivity)
            controller.pause()
            setAccess(false)
            controller.resume()
            assertTrue(browser.views().filterIsInstance<TextView>().any { it.isShown && it.text == "접근 허용" })
            browser.awaitEntries()
        }
    }

    @Test fun grantedAccessListsInternalStorageAndOpensLocalDocuments() {
        mountPrimary()
        setAccess(true)
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use {
            val browser = it.get()
            val root = browser.awaitEntries("소설", "첫 장.txt")
            assertTrue(browser.views().filterIsInstance<TextView>().any { it.text == "내부 저장소" })
            assertNull(shadowOf(browser).nextStartedActivity)
            root.open("소설")
            browser.awaitEntries("봄.txt").open("봄.txt")
            val opened = shadowOf(browser).nextStartedActivity
            assertEquals(ReaderActivity::class.java.name, opened.component?.className)
            assertEquals(Uri.parse("lumi://primary").buildUpon().appendPath("소설").appendPath("봄.txt").build(),
                opened.data)
            Document(browser, requireNotNull(opened.data)).use { book ->
                book.open()
                assertEquals("봄", (book.reading!!.chapter(0).blocks.single() as ReadingBlock.Text).value)
            }
        }
    }

    private fun BrowserActivity.searchFor(query: String) {
        assertTrue(views().any { it.isShown && it.contentDescription == "검색" })
        assertTrue(tap("검색"))
        views().filterIsInstance<EditText>().single { it.isShown }.setText(query)
        shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
    }

    private fun BrowserActivity.awaitLabel(text: String) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (views().filterIsInstance<TextView>().any { it.isShown && it.text.toString() == text }) return
            Thread.sleep(10)
        }
        fail("Expected a visible label: $text")
    }

    @Test fun searchFromEmptyFolderKeepsSameNamedFilesAndClosingRestoresTheFolder() {
        mountPrimary()
        storage.newFolder("Empty")
        storage.newFolder("Shelf", "1").resolve("봄.txt").writeText("다른 책")
        storage.newFile("봄.mp4")
        setAccess(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            home.awaitEntries("Empty", "Shelf", "소설", "첫 장.txt").open("Empty")
            home.awaitLabel(home.getString(R.string.empty_directory))
            home.searchFor("봄")
            val hits = home.awaitEntries("봄.txt", "봄.txt")
            val paths = List(hits.count) { (hits.getItemAtPosition(it) as LibraryEntry).uri.path }
            assertEquals(setOf("/소설/봄.txt", "/Shelf/1/봄.txt"), paths.toSet())
            home.awaitLabel("내부 저장소 / 소설")
            home.awaitLabel("내부 저장소 / Shelf / 1")
            assertTrue(home.tap("검색 닫기"))
            home.awaitLabel(home.getString(R.string.empty_directory))
            assertFalse(home.awaitEntries().isShown)
            assertTrue(home.tab("Empty").isShown)
            assertFalse(home.views().any { it is EditText && it.isShown })
        }
    }

    @Test fun sortedImageSearchOpensTheResultWithItsOwnSiblingFolder() {
        mountPrimary()
        val older = storage.newFile("cover1.png")
        val newer = storage.newFolder("Shelf", "Vol 2").resolve("cover2.png")
        assertTrue(newer.createNewFile())
        assertTrue(older.setLastModified(1_600_000_000_000L))
        assertTrue(newer.setLastModified(1_700_000_000_000L))
        setAccess(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val browser = controller.get()
            browser.awaitEntries("소설", "첫 장.txt", "Shelf", "cover1.png").open("소설")
            browser.awaitEntries("봄.txt")
            browser.searchFor("COVER")
            val hits = browser.awaitEntries("cover1.png", "cover2.png")
            assertEquals(listOf("cover1.png", "cover2.png"), hits.names())
            browser.awaitLabel("이름순")
            assertTrue(browser.tab("이름순").performClick())
            browser.awaitLabel("최신순")
            assertEquals(listOf("cover2.png", "cover1.png"), hits.names())
            hits.open("cover2.png")
            val intent = shadowOf(browser).nextStartedActivity
            assertEquals(ReaderActivity::class.java.name, intent.component?.className)
            assertEquals(Uri.parse("lumi://primary/Shelf/Vol%202/cover2.png"), intent.data)
            assertEquals("lumi://primary/Shelf/Vol%202", intent.getStringExtra(IMAGE_FOLDER))
        }
    }

    @Suppress("DEPRECATION")
    @Test fun latestSearchSurvivesRefreshAndRotationThenBackRestoresGrid() {
        mountPrimary()
        setAccess(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            home.awaitEntries("소설", "첫 장.txt")
            home.tap("격자로 보기")
            home.searchFor("봄")
            val field = home.views().filterIsInstance<EditText>().single()
            field.setText("첫")
            field.setText("없는 이름")
            home.awaitLabel(home.getString(R.string.empty_search))
            field.setText("  소설/봄  ")
            home.awaitLabel("내부 저장소 / 소설")
            assertEquals(1, home.awaitEntries("봄.txt").numColumns)
            storage.root.resolve("소설/봄2.txt").writeText("두 번째")
            home.tap("새로고침")
            home.awaitEntries("봄.txt", "봄2.txt")
            controller.recreate()
            val restored = controller.get()
            restored.awaitEntries("봄.txt", "봄2.txt")
            restored.awaitLabel("  소설/봄  ")
            restored.onBackPressed()
            val grid = restored.awaitEntries("소설", "첫 장.txt")
            shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS)
            assertTrue(grid.numColumns > 1)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun linkedSearchFromRootOpensTheCorrectTreeAndDoesNotOfferDisconnection() {
        connect()
        linkedBrowser().use {
            val browser = it.get()
            browser.awaitEntries("내 책")
            browser.searchFor("소설")
            val hits = browser.awaitEntries("소설")
            browser.awaitLabel("내 책")
            assertFalse(hits.onItemLongClickListener.onItemLongClick(hits, hits.getChildAt(0), 0, 0))
            hits.open("소설")
            browser.awaitEntries("봄.txt")
            browser.onBackPressed()
            browser.awaitEntries("소설", "목차.pdf")
            browser.onBackPressed()
            browser.awaitEntries("내 책")
        }
    }

    @Suppress("DEPRECATION")
    @Test fun openingFolderSearchResultRebuildsTheActualParentChain() {
        mountPrimary()
        val volume = storage.newFolder("Shelf", "Series", "Volume")
        volume.resolve("page.txt").writeText("본문")
        volume.parentFile!!.resolve("index.txt").writeText("목차")
        setAccess(true)
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use { controller ->
            val browser = controller.get()
            browser.awaitEntries("소설", "첫 장.txt", "Shelf").open("소설")
            browser.awaitEntries("봄.txt")
            browser.searchFor("Volume")
            browser.awaitEntries("Volume").open("Volume")
            browser.awaitEntries("page.txt")
            assertFalse(browser.views().any { it is EditText && it.isShown })
            browser.onBackPressed()
            browser.awaitEntries("Volume", "index.txt")
            browser.onBackPressed()
            browser.awaitEntries("Series")
            browser.onBackPressed()
            browser.awaitEntries("소설", "첫 장.txt", "Shelf")
            assertFalse(browser.isFinishing)
        }
    }

    @Test fun mainStartsInFoldersAndKeepsSubfolderSearchAcrossTabChanges() {
        mountPrimary()
        storage.root.resolve("소설/여름.txt").writeText("여름")
        setAccess(true)
        val uri = Uri.parse("lumi://primary").buildUpon().appendPath("첫 장.txt").build()
        History(RuntimeEnvironment.getApplication()).remember(Recent(uri, "첫 장.txt", "txt", 0, 1, 0f))
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            val root = home.awaitEntries("소설", "첫 장.txt")
            assertTrue(root.isShown)
            assertTrue(home.tab("폴더").isSelected)
            assertFalse(home.tab("최근 파일").isSelected)
            assertNull(shadowOf(home).nextStartedActivity)

            root.open("소설")
            home.awaitEntries("봄.txt", "여름.txt")
            home.tap("검색")
            home.views().filterIsInstance<EditText>().single { it.isShown }.setText("봄")
            assertTrue(home.awaitEntries("봄.txt").isShown)

            assertTrue(home.tab("최근 파일").performClick())
            assertTrue(home.tab("최근 파일").isSelected)
            assertFalse(home.tab("폴더").isSelected)
            assertFalse(home.views().any { it.isShown && (it is GridView || it is EditText) })
            assertTrue(home.views().filterIsInstance<TextView>().any { it.isShown && it.text == "첫 장.txt" })

            assertTrue(home.tab("폴더").performClick())
            assertTrue(home.tab("폴더").isSelected)
            assertFalse(home.tab("최근 파일").isSelected)
            assertTrue(home.awaitEntries("봄.txt").isShown)
            val search = home.views().filterIsInstance<EditText>().single { it.isShown }
            assertEquals("봄", search.text.toString())
            search.text.clear()
            assertTrue(home.awaitEntries("봄.txt", "여름.txt").isShown)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun rotationRestoresRecentsAndBackRevealsTheFolderButFreshLaunchStartsAtRoot() {
        mountPrimary()
        setAccess(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            home.awaitEntries("소설", "첫 장.txt").open("소설")
            assertTrue(home.awaitEntries("봄.txt").isShown)
            assertTrue(home.tab("최근 파일").performClick())
            controller.recreate()
            val restored = controller.get()
            assertTrue(restored.tab("최근 파일").isSelected)
            assertFalse(restored.tab("폴더").isSelected)
            assertFalse(restored.views().any { it is GridView && it.isShown })
            restored.onBackPressed()
            assertFalse(restored.isFinishing)
            assertTrue(restored.tab("폴더").isSelected)
            assertFalse(restored.tab("최근 파일").isSelected)
            assertTrue(restored.awaitEntries("봄.txt").isShown)
        }
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val fresh = controller.get()
            assertTrue(fresh.tab("폴더").isSelected)
            assertTrue(fresh.awaitEntries("소설", "첫 장.txt").isShown)
        }
    }

    private fun MainActivity.tab(title: String) = views().filterIsInstance<TextView>()
        .first { it.isShown && it.text.toString() == title }

    @Test @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun folderControlsAndPermissionsStayScopedToTheFolderTab() {
        mountPrimary()
        setAccess(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            home.awaitEntries("소설", "첫 장.txt")
            val actions = listOf("검색", "격자로 보기", "새로고침", "저장 위치")
            fun visibleActions() = home.views().filter { it.isShown }
                .mapNotNull { it.contentDescription?.toString() }.toList()
            assertTrue(visibleActions().containsAll(actions))
            home.tap("격자로 보기")
            home.tab("이름순").performClick()
            assertTrue(home.tab("최신순").isShown)
            home.tap("새로고침")
            assertTrue(home.awaitEntries("소설", "첫 장.txt").numColumns > 1)
            home.tap("목록으로 보기")
            home.awaitEntries("소설", "첫 장.txt").open("소설")
            home.awaitEntries("봄.txt")
            home.tap("뒤로")
            home.awaitEntries("소설", "첫 장.txt")
            home.tab("최근 파일").performClick()
            assertTrue(visibleActions().none { it in actions })
            controller.pause()
            setAccess(false)
            controller.resume()
            assertTrue(home.tab("최근 파일").isSelected)
            home.tab("폴더").performClick()
            assertTrue(home.tab("접근 허용").isShown)
            assertTrue(visibleActions().none { it in actions })
            assertFalse(home.awaitEntries().isShown)
        }
    }

    @Test fun localReadingResumesOnlyAfterPermissionReturns() {
        mountPrimary()
        setAccess(false)
        val app = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("lumi://primary").buildUpon().appendPath("첫 장.txt").build()
        History(app).remember(Recent(uri, "첫 장.txt", "txt", 0, 1, 0f))
        Robolectric.buildActivity(MainActivity::class.java).setup().use { home ->
            assertTrue(home.get().tab("최근 파일").performClick())
            val title = home.get().views().filterIsInstance<TextView>().first { it.isShown && it.text == "첫 장.txt" }
            (title.parent as View).performClick()
            val open = shadowOf(home.get()).nextStartedActivity
            assertEquals(BrowserActivity::class.java.name, open.component?.className)
            assertEquals(uri, open.data)
            Robolectric.buildActivity(BrowserActivity::class.java, open).setup().use { controller ->
                assertNull(shadowOf(controller.get()).nextStartedActivity)
                controller.pause()
                setAccess(true)
                controller.resume()
                val resumed = shadowOf(controller.get()).nextStartedActivity
                assertEquals(ReaderActivity::class.java.name, resumed.component?.className)
                assertEquals(uri, resumed.data)
            }
        }
    }

    @Test fun externalReaderRejectsPrivateAppUris() {
        val uri = Uri.parse("lumi://primary/book.txt")
        Robolectric.buildActivity(ExternalReaderActivity::class.java, Intent(Intent.ACTION_VIEW, uri))
            .create().use { assertTrue(it.get().isFinishing) }
    }

    @Test fun storageMenuOpensLinkedFoldersWithoutAskingAgain() {
        mountPrimary()
        setAccess(true)
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use { controller ->
            val browser = controller.get()
            browser.awaitEntries("소설", "첫 장.txt")
            browser.tap("저장 위치")
            for (i in 1..200) {
                shadowOf(Looper.getMainLooper()).idle()
                if (ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true) break
                Thread.sleep(10)
            }
            val list = ShadowAlertDialog.getLatestAlertDialog().listView
            val last = list.count - 1
            assertEquals("연결한 폴더", list.getItemAtPosition(last))
            list.performItemClick(list.adapter.getView(last, null, list), last, list.adapter.getItemId(last))
            assertTrue(shadowOf(browser).nextStartedActivity.getBooleanExtra(BrowserActivity.EXTRA_LINKED, false))
        }
    }

    @Test @Config(sdk = [29])
    fun legacyReadGrantOpensRootAndRemembersCurrentFolderDuringRotation() {
        mountPrimary()
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use { controller ->
            controller.get().awaitEntries("소설", "첫 장.txt").open("소설")
            controller.get().awaitEntries("봄.txt")
            controller.recreate()
            val restored = controller.get()
            restored.awaitEntries("봄.txt")
            restored.tap("뒤로")
            restored.awaitEntries("소설", "첫 장.txt")
            restored.tap("뒤로")
            assertTrue(restored.isFinishing)
        }
    }

    @Test @Config(sdk = [29])
    fun legacyDevicesRequestReadPermissionAndStayInTheBrowserOnDenial() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        Robolectric.buildActivity(BrowserActivity::class.java).setup().use {
            val browser = it.get()
            assertNull(shadowOf(browser).nextStartedActivity)
            browser.allowAccess()
            val request = shadowOf(browser).lastRequestedPermission
            assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(browser).nextStartedActivity.action)
            assertArrayEquals(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), request.requestedPermissions)
            browser.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED))
            assertFalse(browser.isFinishing)
            assertNull(shadowOf(browser).nextStartedActivity)
            assertTrue(browser.views().filterIsInstance<TextView>().any { it.isShown && it.text == "접근 허용" })
            val linked = browser.getString(R.string.use_linked)
            browser.views().filterIsInstance<TextView>().first { it.text == linked }.performClick()
            val fallback = shadowOf(browser).nextStartedActivity
            assertEquals(BrowserActivity::class.java.name, fallback.component?.className)
            assertTrue(fallback.getBooleanExtra(BrowserActivity.EXTRA_LINKED, false))
        }
    }

    private fun BrowserActivity.allowAccess() {
        val button = views().filterIsInstance<TextView>().first { it.isShown && it.text == "접근 허용" }
        assertTrue(button.performClick())
    }

    private fun mountPrimary() {
        storage.newFile("첫 장.txt").writeText("첫 장")
        storage.newFile("영화.mp4")
        storage.newFolder("소설").resolve("봄.txt").writeText("봄")
        mountTestVolume(storage.root)
    }

    private fun linkedBrowser() = Robolectric.buildActivity(BrowserActivity::class.java,
        Intent(RuntimeEnvironment.getApplication(), BrowserActivity::class.java)
            .putExtra(BrowserActivity.EXTRA_LINKED, true)).setup()

    @Test fun emptyBrowserWaitsForExplicitFolderConnection() {
        linkedBrowser().use {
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
        linkedBrowser().use {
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
        linkedBrowser().use { controller ->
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
            for (i in 1..200) {
                shadowOf(Looper.getMainLooper()).idle()
                if (restored.views().filterIsInstance<TextView>().any { it.isShown && it.text == "폴더 연결" }) break
                Thread.sleep(10)
            }
            restored.awaitEntries()
            assertTrue(Library(restored).roots().isEmpty())
            assertTrue(restored.contentResolver.persistedUriPermissions.isEmpty())
        }
    }

    @Test fun compactFileGridKeepsNamesAndFolderDatesAndRestoresListDetails() {
        val books = storage.newFolder("Books")
        val folder = books.resolve("Archive").apply { mkdir() }
        val names = listOf("A.part.TXT", "B.pdf", "C.epub", "D.txt", "E.txt")
        names.forEach { books.resolve(it).writeBytes(ByteArray(2048)) }
        mountTestVolume(storage.root)
        setAccess(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            home.awaitEntries("Books").open("Books")
            val expected = listOf(folder.name) + names
            val grid = home.awaitEntries(*expected.toTypedArray())
            shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS)
            fun labels(cell: View) = home.views(cell).filterIsInstance<TextView>()
                .filter { it.visibility == View.VISIBLE }.map { it.text.toString() }.toList()
            fun date(modified: Long) = DateFormat.getDateFormat(home).format(Date(modified))
            val file = books.resolve(names.first())
            val detail = "TXT · ${Formatter.formatShortFileSize(home, file.length())} · ${date(file.lastModified())}"
            val folderLabels = listOf(folder.name, date(folder.lastModified()))
            assertEquals(listOf(file.name, detail), labels(grid.getChildAt(1)))

            home.tap("격자로 보기")
            shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS)
            assertTrue(grid.numColumns in 2 until expected.size)
            assertEquals(folderLabels, labels(grid.getChildAt(0)))
            names.forEachIndexed { index, name ->
                assertEquals(listOf(name), labels(grid.getChildAt(index + 1)))
            }
            val firstRow = grid.getChildAt(0)
            val mixed = grid.getChildAt(grid.numColumns - 1)
            val fileOnly = grid.getChildAt(grid.numColumns)
            assertEquals(firstRow.bottom, mixed.bottom)
            assertTrue(fileOnly.top >= firstRow.bottom)
            assertTrue(fileOnly.height < mixed.height)

            val recycled = grid.adapter.getView(0, null, grid)
            for (position in listOf(grid.numColumns, 1, 0)) {
                assertSame(recycled, grid.adapter.getView(position, recycled, grid))
                assertEquals(labels(grid.getChildAt(position)), labels(recycled))
            }
            home.tap("목록으로 보기")
            shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS)
            assertEquals(1, grid.numColumns)
            assertEquals(folderLabels, labels(grid.getChildAt(0)))
            assertEquals(listOf(file.name, detail), labels(grid.getChildAt(1)))
        }
    }

    @Test @Config(qualifiers = "w800dp-h600dp-night-mdpi")
    fun gridAndListShareTheCurrentFolderAndSearch() {
        connect()
        linkedBrowser().use {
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
