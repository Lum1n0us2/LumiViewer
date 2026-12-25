package io.github.lumi.viewer

import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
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
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EpubBookmarkTest {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val main get() = shadowOf(Looper.getMainLooper())
    private val recent get() = History(app).list().single()
    private val paragraph = "첫 장의 문단 73."

    @Before fun setUp() {
        mountTestVolume(files.root)
        setAccess(true)
        app.settings.edit().putBoolean(PAGED, false).putString(TEXT_EFFECT, TurnEffect.NONE.name).apply()
        epub(files.newFile("story.epub"), (1..140).joinToString("") { "<p>첫 장의 문단 $it.</p>" })
    }

    private fun open() = Robolectric.buildActivity(ReaderActivity::class.java,
        Intent(app, ReaderActivity::class.java).setData(Uri.parse("lumi://primary/story.epub"))).setup()

    private fun View.nodes(): Sequence<View> = sequence {
        yield(this@nodes)
        if (this@nodes is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
    }

    private fun <T : Any> await(name: String, find: () -> T?): T {
        repeat(400) {
            main.idleFor(20, TimeUnit.MILLISECONDS)
            find()?.let { return it }
            Thread.sleep(10)
        }
        error("Missing $name")
    }

    private fun ReaderActivity.views() = findViewById<View>(android.R.id.content).nodes()
    private fun ReaderActivity.button(title: String) = views().single { it.contentDescription == title }
    private fun ReaderActivity.scroll() = views().filterIsInstance<ScrollView>().single()
    private fun ReaderActivity.awaitText(text: String) = await(text) {
        views().filterIsInstance<PaperSurface>().single().nodes().filterIsInstance<TextView>()
            .firstOrNull { it.isLaidOut && it.isShown && text in it.text }
    }

    private fun ReaderActivity.bookmarkAction(suffix: String) {
        tapReaderCenter()
        val button = button("책갈피")
        assertTrue(button.isShown && button.performClick())
        val dialog = checkNotNull(ShadowAlertDialog.getLatestAlertDialog())
        val item = await(suffix) {
            checkNotNull(dialog.window).decorView.nodes().singleOrNull {
                it.isShown && it.contentDescription?.endsWith(suffix) == true
            }
        }
        assertTrue(item.performClick())
        main.idle()
        assertFalse(dialog.isShowing)
    }

    private fun markFirstChapterAndLeaveOnSecond(): Int = open().use { controller ->
        val reader = controller.get()
        val text = reader.awaitText(paragraph)
        val scroll = reader.scroll()
        // Measure the line in the actual EPUB rather than assuming a particular font or line height.
        val line = text.layout.getLineForOffset(text.text.indexOf(paragraph))
        val top = text.totalPaddingTop + text.layout.getLineTop(line) + 3
        val point = Rect(0, top, 1, top + 1)
        (scroll.getChildAt(0) as ViewGroup).offsetDescendantRectToMyCoords(text, point)
        scroll.scrollTo(0, point.top)
        assertTrue(scroll.scrollY > scroll.height)
        assertEquals(point.top, scroll.scrollY)
        reader.bookmarkAction("책갈피 추가")
        assertEquals(point.top, scroll.scrollY)
        val next = reader.button("다음 페이지")
        assertTrue(next.isShown && next.performClick())
        reader.awaitText("두 번째 장")
        assertEquals(1, recent.index)
        point.top
    }

    private fun ReaderActivity.jumpToMark(): TextView {
        awaitText("두 번째 장")
        assertEquals(1, recent.index)
        bookmarkAction("이동")
        val text = awaitText(paragraph)
        assertFalse(button("책갈피").isShown)
        assertEquals(0, recent.index)
        return text
    }

    @Test fun reopeningAndJumpingToBookmarkRestoresChapterAndScrollWithinTheLine() {
        val y = markFirstChapterAndLeaveOnSecond()
        open().use { controller ->
            val reader = controller.get()
            reader.jumpToMark()
            assertTrue(reader.scroll().scrollY in y - 1..y + 1)
        }
    }

    @Test fun scrollingBookmarkFindsTheSameParagraphAfterRepagination() {
        markFirstChapterAndLeaveOnSecond()
        app.settings.edit().putBoolean(PAGED, true).putInt("font", 26).apply()
        open().use { controller ->
            val reader = controller.get()
            val text = reader.jumpToMark()
            assertTrue(reader.views().any { it is TextPageFrame && it.isShown })
            val line = text.layout.getLineForOffset(text.text.indexOf(paragraph))
            val bounds = Rect()
            assertTrue(text.getLocalVisibleRect(bounds))
            val middle = (text.layout.getLineTop(line) + text.layout.getLineBottom(line)) / 2
            assertTrue(bounds.contains(text.width / 2, text.totalPaddingTop + middle))
        }
    }
}
