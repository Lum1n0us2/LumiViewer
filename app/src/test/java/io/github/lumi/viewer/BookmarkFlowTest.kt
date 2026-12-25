package io.github.lumi.viewer

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BookmarkFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val uri = Uri.parse("lumi://primary/pages.zip")
    private val store get() = Bookmarks(app, uri)
    private val main get() = shadowOf(Looper.getMainLooper())
    private fun idle() = main.idleFor(100, TimeUnit.MILLISECONDS)

    @Before fun prepare() {
        mountTestVolume(tmp.root)
        setAccess(true)
        app.settings.edit().putString(IMAGE_EFFECT, TurnEffect.NONE.name)
            .putString(TEXT_EFFECT, TurnEffect.NONE.name).putBoolean(SHOW_INNER_NAME, true).apply()
        ZipOutputStream(tmp.newFile("pages.zip").outputStream()).use { out ->
            for (i in 1..6) {
                out.putNextEntry(ZipEntry("이미지/$i.png"))
                out.write(png(i))
                out.closeEntry()
            }
        }
    }

    private fun png(i: Int) = ByteArrayOutputStream().apply {
        Bitmap.createBitmap(40 + i, 90, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
    }.toByteArray()

    private fun open(file: Uri = uri, folder: String? = null) = Robolectric.buildActivity(
        ReaderActivity::class.java, Intent(app, ReaderActivity::class.java).setData(file)
            .putExtra(IMAGE_FOLDER, folder)
    ).setup()

    private fun View.nodes(): Sequence<View> = sequence {
        yield(this@nodes)
        if (this@nodes is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
    }

    private fun ReaderActivity.views() = findViewById<View>(android.R.id.content).nodes()
    private fun ReaderActivity.button(name: String) = views().single { it.contentDescription == name }
    private fun await(ready: () -> Boolean) {
        repeat(400) {
            idle()
            if (ready()) return
            Thread.sleep(10)
        }
        fail("Expected page did not appear")
    }

    private fun ReaderActivity.waitForImages(vararg pages: Int) = await {
        views().filterIsInstance<ZoomView>().filter { it.isLaidOut }
            .map { (it.drawable as BitmapDrawable).bitmap.width }.toList() == pages.map { 40 + it }
    }

    private fun ReaderActivity.list(): AlertDialog {
        if (!button("책갈피").isShown) tapReaderCenter()
        val control = button("책갈피")
        assertTrue(control.isShown && control.performClick())
        idle()
        return checkNotNull(ShadowAlertDialog.getLatestAlertDialog()).also { assertTrue(it.isShowing) }
    }

    private fun AlertDialog.visible() = checkNotNull(window).decorView.nodes().filter { it.isShown }
    private fun AlertDialog.tap(label: String) {
        val control = visible().filter { it.isClickable }.single { it.contentDescription == label || it is TextView && it.text == label }
        // Dispatch touch through the real ListView so disabled rows or overlapping
        // hit targets cannot pass by merely calling performClick on their children.
        val xy = IntArray(2)
        control.getLocationInWindow(xy)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                xy[0] + control.width / 2f, xy[1] + control.height / 2f, 0)
            dispatchTouchEvent(event)
            event.recycle()
            idle()
        }
    }

    @Test fun multipleZipMarksSurviveHistoryRemovalAndJumpToOriginalImagesAfterReversing() {
        open().use { controller ->
            val reader = controller.get()
            reader.waitForImages(1)
            reader.list().tap("1쪽에 책갈피 추가")
            assertTrue(reader.button("책갈피").isSelected)
            reader.button("다음 페이지").performClick()
            reader.waitForImages(2)
            reader.list().tap("2쪽에 책갈피 추가")
            reader.button("다음 페이지").performClick()
            reader.waitForImages(3)
            assertFalse(reader.button("책갈피").isSelected)
        }
        History(app).remove(uri)
        assertEquals(listOf(0, 1), store.list().map { it.source })
        app.settings.edit().putString(IMAGE_ORDER, ImageOrder.DESCENDING.name).apply()
        open().use { controller ->
            val reader = controller.get()
            reader.waitForImages(6)
            reader.list().tap("5쪽, 2.png 위치로 이동")
            reader.waitForImages(2)
            assertEquals(1, History(app).list().single().index)
            assertFalse(reader.button("책갈피").isShown)
            val dialog = reader.list()
            assertTrue(dialog.visible().none { it.contentDescription?.endsWith("책갈피 추가") == true })
            dialog.tap("5쪽 책갈피 삭제")
            dialog.tap("취소")
            assertEquals(2, store.list().size)
            dialog.tap("5쪽 책갈피 삭제")
            dialog.tap("삭제")
            assertEquals(0, store.list().single().source)
            assertFalse(reader.button("책갈피").isSelected)
            dialog.tap("6쪽, 1.png 위치로 이동")
            reader.waitForImages(1)
        }
    }

    @Test @Config(qualifiers = "w800dp-h420dp-land-night-mdpi")
    fun rightPageInSpreadIsIndividuallyAddressableAndRespectsPrivacy() {
        open().use { controller ->
            val reader = controller.get()
            reader.waitForImages(1, 2)
            reader.window.addFlags(FLAG_SECURE)
            val dialog = reader.list()
            assertEquals(FLAG_SECURE, checkNotNull(dialog.window).attributes.flags and FLAG_SECURE)
            dialog.tap("2쪽에 책갈피 추가")
            assertEquals(1, store.list().single().source)
            reader.button("다음 페이지").performClick()
            reader.waitForImages(3, 4)
        }
        app.settings.edit().putBoolean(WIDE, false).apply()
        open().use { controller ->
            val reader = controller.get()
            reader.waitForImages(3)
            reader.list().tap("2쪽, 2.png 위치로 이동")
            reader.waitForImages(2)
        }
    }

    @Test fun folderMarksAreSharedBetweenSiblingsButNotOtherBooks() {
        val folder = tmp.newFolder("album")
        for (i in 1..3) folder.resolve("$i.png").writeBytes(png(i))
        val root = "lumi://primary/album"
        open(Uri.parse("$root/1.png"), root).use { controller ->
            controller.get().waitForImages(1)
            controller.get().list().tap("1쪽에 책갈피 추가")
        }
        assertTrue(store.list().isEmpty())
        open(Uri.parse("$root/3.png"), root).use { controller ->
            controller.get().waitForImages(3)
            controller.get().list().tap("1쪽, 1.png 위치로 이동")
            controller.get().waitForImages(1)
        }
    }

    @Test fun shuffleAllowsExplicitBookmarksWithoutAnAutomaticHistoryEntry() {
        app.settings.edit().putString(IMAGE_ORDER, ImageOrder.RANDOM.name).apply()
        open().use { controller ->
            val reader = controller.get()
            await { reader.views().any { it is ZoomView && it.isLaidOut } }
            reader.list().tap("1쪽에 책갈피 추가")
            val source = store.list().single().source + 1
            reader.button("다음 페이지").performClick()
            await { reader.views().any { it is ZoomView && it.contentDescription.endsWith("2페이지") } }
            reader.list().tap("1쪽, $source.png 위치로 이동")
            reader.waitForImages(source)
        }
        assertTrue(History(app).list().isEmpty())
        assertEquals(1, store.list().size)
    }

    @Test fun textPagesRestoreActualContentsAndDeletingTheLastMarkRestoresTheAddAction() {
        tmp.newFile("book.txt").writeText((1..180).joinToString("\n") { "이야기 $it" })
        val book = Uri.parse("lumi://primary/book.txt")
        app.settings.edit().putBoolean(PAGED, true).apply()
        fun ReaderActivity.page() = views().filterIsInstance<TextPageFrame>().singleOrNull()
            ?.nodes()?.filterIsInstance<TextView>()?.firstOrNull()?.text?.toString()
        val second = open(book).use { controller ->
            val reader = controller.get()
            await { reader.page() != null }
            reader.tapReaderCenter()
            reader.button("다음 페이지").performClick()
            idle()
            val text = checkNotNull(reader.page())
            reader.list().tap("2쪽에 책갈피 추가")
            reader.button("다음 페이지").performClick()
            idle()
            assertNotEquals(text, reader.page())
            text
        }
        open(book).use { controller ->
            val reader = controller.get()
            await { reader.page() != null }
            assertNotEquals(second, reader.page())
            reader.list().tap("2쪽 위치로 이동")
            await { reader.page() == second }
            val dialog = reader.list()
            dialog.tap("2쪽 책갈피 삭제")
            dialog.tap("삭제")
            assertTrue(Bookmarks(app, book).list().isEmpty())
            assertTrue(dialog.visible().any { it.contentDescription == "2쪽에 책갈피 추가" })
            dialog.tap("책갈피 닫기")
            assertFalse(dialog.isShowing)
        }
    }

    @Test fun storageIsScopedAndRejectsDuplicateIdentities() {
        val first = Bookmark(3, zipId = "7/42")
        store.add(first)
        store.add(first.copy(source = 4))
        assertEquals(listOf(first), store.list())
        val other = Bookmarks(app, Uri.parse("lumi://primary/other/pages.zip"))
        assertTrue(other.list().isEmpty())
        val text = Bookmark(2, anchor = TextAnchor(148, -14), leaf = 4, percent = 26)
        other.add(text)
        other.add(text.copy(leaf = 5))
        store.remove(first)
        assertTrue(store.list().isEmpty())
        assertEquals(listOf(text), other.list())
    }
}
