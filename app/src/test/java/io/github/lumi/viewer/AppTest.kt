package io.github.lumi.viewer

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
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
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h568dp-mdpi")
class AppTest {
    @get:Rule val tmp = TemporaryFolder()
    private val uri = Uri.parse("content://lumi-test/sample.txt")
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun setUpStorage() {
        mountTestVolume(tmp.root)
        setAccess(false)
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun Activity.views() = views(findViewById(android.R.id.content))
    private fun Activity.control(description: String) = views().first { it.contentDescription == description }
    private fun Activity.labelled(value: String) = views().filterIsInstance<TextView>().first { it.text.toString() == value }

    @Test fun launcherShowsAccessInFoldersAndLetsUsersVisitEmptyRecentsWithoutGrantingAccess() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val home = controller.get()
        assertTrue(home.labelled("폴더").isSelected)
        assertTrue(home.labelled("접근 허용").isShown)
        assertNull(shadowOf(home).nextStartedActivity)
        home.labelled("최근 파일").performClick()
        assertFalse(home.labelled("접근 허용").isShown)
        assertTrue(home.labelled("아직 연 파일이 없습니다").isShown)
        home.labelled("폴더로 이동").performClick()
        assertTrue(home.labelled("접근 허용").isShown)
        assertFalse(home.labelled("아직 연 파일이 없습니다").isShown)
        home.labelled("최근 파일").performClick()
        home.control("어두운 화면으로 전환").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(controller.get().dark)
        assertTrue(controller.get().labelled("최근 파일").isSelected)
        controller.get().control("밝은 화면으로 전환").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(controller.get().dark)
        assertTrue(controller.get().labelled("아직 연 파일이 없습니다").isShown)
        controller.close()
    }

    @Test fun launcherIgnoresPrivateNavigationExtrasAndData() {
        val intent = Intent(app, MainActivity::class.java)
            .setData(Uri.parse("lumi://primary/secret.txt"))
            .putExtra(BrowserActivity.EXTRA_LINKED, true)
        Robolectric.buildActivity(MainActivity::class.java, intent).setup().use { controller ->
            val home = controller.get()
            assertTrue(home.labelled("접근 허용").isShown)
            assertNull(shadowOf(home).nextStartedActivity)
            controller.pause()
            setAccess(true)
            controller.resume()
            home.await("내부 저장소")
            assertFalse(home.isFinishing)
            assertNull(shadowOf(home).nextStartedActivity)
        }
    }

    @Test fun tabButtonsWorkWithTheKeyboardAndKeepTheirPositionsOnNarrowScreens() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            val folder = home.labelled("폴더")
            val recent = home.labelled("최근 파일")
            val theme = home.control("어두운 화면으로 전환")
            val positions = listOf(folder, recent, theme).map { it.left to it.right }
            assertTrue(folder.right <= recent.left && recent.right <= theme.left)
            for (tab in listOf(folder, recent)) {
                assertTrue(tab.width >= home.dp(48) && tab.height >= home.dp(48))
                assertEquals(1, tab.lineCount)
            }
            assertTrue(recent.requestFocusFromTouch())
            for (event in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertTrue(home.dispatchKeyEvent(KeyEvent(event, KeyEvent.KEYCODE_ENTER)))
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(recent.isSelected)
            assertTrue(home.labelled("폴더로 이동").isShown)
            assertEquals(positions, listOf(folder, recent, theme).map { it.left to it.right })
        }
    }

    @Test fun historyRefreshesAfterReadingAndRemovingTheLastEntry() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            home.labelled("최근 파일").performClick()
            assertTrue(home.labelled("아직 연 파일이 없습니다").isShown)
            controller.pause()
            History(app).remember(Recent(uri, "이어서.txt", "txt", 1, 3, 0.25f))
            controller.resume()
            assertTrue(home.labelled("이어서.txt").isShown)
            assertTrue(home.labelled("2 / 3").isShown)
            home.control("이어서.txt 기록 삭제").performClick()
            assertTrue(home.labelled("아직 연 파일이 없습니다").isShown)
            assertTrue(History(app).list().isEmpty())
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactRecentRowsKeepPageCountsBesideLongNamesAndSkipSinglePageMetadata() {
        val book = Recent(uri, "바다로 가는 기차를 타고 떠난 긴 여행 이야기 10권.zip", "zip", 120, 300, 0f)
        val image = Recent(Uri.withAppendedPath(uri, "1"), "사진.png", "png", 0, 1, 0f)
        History(app).apply { remember(image); remember(book) }
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            home.labelled("최근 파일").performClick()
            shadowOf(Looper.getMainLooper()).idleFor(64, java.util.concurrent.TimeUnit.MILLISECONDS)
            val name = home.labelled(book.name)
            val pages = home.labelled("121 / 300")
            val row = name.parent as View
            assertSame(row, pages.parent)
            assertTrue(name.width > 0 && name.right <= pages.left && pages.right <= row.width)
            assertTrue(name.layout.getEllipsisCount(0) > 0)
            assertEquals(1, pages.lineCount)
            assertTrue(row.height in home.dp(48)..home.dp(56))
            assertEquals(listOf(book.name, "121 / 300"), views(row).filterIsInstance<TextView>().map { it.text.toString() }.toList())
            val single = home.labelled(image.name).parent as View
            assertEquals(1, views(single).filterIsInstance<TextView>().count())
            assertEquals(row.height, single.height)
            assertTrue(row.performClick())
            assertEquals(book.uri, shadowOf(home).nextStartedActivity.data)
        }
    }

    @Test @Config(qualifiers = "w800dp-h600dp-night-mdpi")
    fun recentListDeduplicatesReopensAndRemovesEntries() {
        val history = History(app)
        for (n in 0..20) history.remember(Recent(Uri.withAppendedPath(uri, "$n"), "짧은 글$n", "txt", 0, 1, 0f))
        val book = Recent(uri, "기록.txt", "txt", 2, 4, 0.25f)
        history.remember(book)
        history.remember(book)
        assertEquals(20, history.list().size)
        assertEquals(book, history.list().first())
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val home = controller.get()
        assertTrue(home.dark)
        home.labelled("최근 파일").performClick()
        (home.labelled(book.name).parent as View).performClick()
        assertEquals(uri, shadowOf(home).nextStartedActivity.data)
        home.control("기록.txt 기록 삭제").performClick()
        assertFalse(history.list().any { it.uri == uri })
        controller.close()
    }

    private fun Activity.await(text: String) {
        for (i in 1..300) {
            shadowOf(Looper.getMainLooper()).idle()
            if (views().filterIsInstance<TextView>().any { it.text.startsWith(text) }) return
            Thread.sleep(10)
        }
        fail("Expected $text, had " + views().filterIsInstance<TextView>().map { it.text.take(50) }.toList())
    }

    @Test fun readerNavigatesAndResumesText() {
        val file = tmp.newFile("sample.txt")
        file.writeText("첫 장\n" + "a".repeat(24567) + "\n두 번째 장")
        val provider = Provider(file)
        provider.attachInfo(app, android.content.pm.ProviderInfo().apply {
            authority = uri.authority
            exported = true
        })
        ShadowContentResolver.registerProviderInternal(uri.authority, provider)
        Document(app, uri).use { it.open() }
        val controller = Robolectric.buildActivity(ReaderActivity::class.java, Intent(Intent.ACTION_VIEW, uri)).setup()
        val reader = controller.get()
        reader.await("첫 장")
        reader.tapReaderCenter()
        assertTrue(reader.control("글자 키우기").isShown)
        assertTrue(reader.control("다음 페이지").isShown)
        reader.control("글자 키우기").performClick()
        reader.await("첫 장")
        assertEquals(20, app.settings.getInt("font", 0))
        reader.control("글자 줄이기").performClick()
        reader.await("첫 장")
        assertEquals(18, app.settings.getInt("font", 0))
        reader.control("다음 페이지").performClick()
        reader.await("두 번째 장")
        assertEquals(1, (reader.control("읽는 위치") as SeekBar).progress)
        reader.control("이전 페이지").performClick()
        reader.await("첫 장")
        reader.control("읽는 위치").onKeyDown(android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
            android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        reader.await("두 번째 장")
        controller.recreate()
        controller.get().await("두 번째 장")
        assertTrue(controller.get().control("뒤로").isShown)
        controller.get().control("뒤로").performClick()
        assertTrue(controller.get().isFinishing)
        controller.close()
    }

    @Test fun unsupportedInputOffersRetryAndDoesNotEnterHistory() {
        val controller = Robolectric.buildActivity(ReaderActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse("file:///sample.txt"))).setup()
        controller.get().await("파일을 찾거나")
        assertTrue(controller.get().control("뒤로").isShown)
        controller.get().labelled("다시 시도").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        controller.get().await("파일을 찾거나")
        assertTrue(History(app).list().isEmpty())
        controller.close()
    }

    private class Provider(val file: File) : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "text/plain"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(file.name)) }
        override fun openFile(uri: Uri, mode: String) =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }
}
