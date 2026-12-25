package io.github.lumi.viewer

import android.graphics.Bitmap
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "mdpi")
class TextAnchorTest {
    @get:Rule val files = TemporaryFolder()
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Lumi)

    private fun ReadingChapter.scroll(width: Int, height: Int, font: Int) = ScrollView(context).apply {
        addView(view(context, font), MATCH_PARENT, WRAP_CONTENT)
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
    }

    private val ScrollView.column get() = (getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
    private val ScrollView.lastY get() = getChildAt(0).height - height

    private fun ScrollView.capture(y: Int): TextAnchor {
        scrollTo(0, y)
        assertEquals(y, scrollY)
        val anchor = scrollAnchor()
        assertEquals("Restoring $anchor", y, scrollFor(anchor))
        return anchor
    }

    @Test fun txtBookmarksTrackTheOriginalUtf16TextAcrossReflowAndReadingModes() {
        val text = (1..32).joinToString("\n") { "한글 𠀀 $it. The same words fit on different lines." }
        val file = files.newFile("book.txt").apply { writeText(text) }
        val chapter = ReadingBook(file, "txt").use { it.chapter(0) }
        val original = chapter.scroll(360, 320, 18)
        val body = original.column.getChildAt(0) as TextView
        val line = body.layout.lineCount / 3
        val saved = original.capture(body.top + body.totalPaddingTop + body.layout.getLineTop(line) + 5)
        assertEquals(TextAnchor(body.layout.getLineStart(line), 5), saved)

        val narrow = chapter.scroll(244, 280, 26)
        val reflowed = narrow.column.getChildAt(0) as TextView
        fun checkLine(anchor: TextAnchor) {
            val target = reflowed.layout.getLineForOffset(anchor.offset)
            val y = reflowed.top + reflowed.totalPaddingTop + reflowed.layout.getLineTop(target)
            assertEquals(y + anchor.inset, narrow.scrollFor(anchor))
        }
        checkLine(saved)
        val pages = chapter.paginate(context, 20, 310, 264)
        val selected = pages.pageFor(saved)
        assertTrue(selected in 1 until pages.lastIndex)
        val first = pages.pageAnchor(selected)
        assertTrue(saved.offset in first.offset until pages.pageAnchor(selected + 1).offset)
        checkLine(first)

        var offset = 0
        for ((leaf, page) in pages.withIndex()) {
            val block = page.blocks.single() as ReadingBlock.Text
            assertEquals(TextAnchor(offset), pages.pageAnchor(leaf))
            assertEquals(leaf, pages.pageFor(TextAnchor(offset)))
            offset += block.value.length
            assertEquals(leaf, pages.pageFor(TextAnchor(offset - 1)))
        }
        assertEquals(text.length, offset)
    }

    @Test fun epubPicturesCountOnceAndEveryPixelIncludingTheGapsRoundTrips() {
        val heading = "제목 𠀀"
        val image = ByteArrayOutputStream().apply {
            val bitmap = Bitmap.createBitmap(120, 220, Bitmap.Config.ARGB_8888)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this))
        }.toByteArray()
        val html = """<h1>$heading</h1><img src="../cover.jpg" alt="바다"/><p>${"다음 문장. ".repeat(60)}</p>"""
        val chapter = ReadingBook(epub(files.newFile(), html, image), "epub").use { it.chapter(0) }
        val pages = chapter.paginate(context, 18, 320, 220)
        assertEquals(TextAnchor(heading.length), pages.pageAnchor(1))
        assertEquals(TextAnchor(heading.length + 1), pages.pageAnchor(2))
        val scroll = chapter.scroll(320, 220, 18)
        val picture = scroll.column.getChildAt(1)
        val after = scroll.column.getChildAt(2) as TextView
        assertEquals(TextAnchor(heading.length, -7), scroll.capture(picture.top - 7))
        assertEquals(1, pages.pageFor(scroll.capture(picture.top + picture.height / 2)))
        assertEquals(picture.top, scroll.scrollFor(pages.pageAnchor(1)))
        assertEquals(TextAnchor(heading.length + 1, -4), scroll.capture(after.top + after.totalPaddingTop - 4))
        assertEquals(after.top + after.totalPaddingTop, scroll.scrollFor(pages.pageAnchor(2)))
        for (y in 0..scroll.lastY) scroll.capture(y)
    }

    @Test fun emptyAndOutOfRangeBookmarksAreSafeEvenWithATrailingBlankLine() {
        val empty = emptyList<ReadingChapter>()
        assertEquals(TextAnchor(0), empty.pageAnchor(42))
        assertEquals(0, empty.pageFor(TextAnchor(42)))
        assertEquals(0, ScrollView(context).scrollFor(TextAnchor(Int.MAX_VALUE)))
        val chapter = ReadingChapter(listOf(ReadingBlock.Text("첫 줄\n"), ReadingBlock.Text("끝\n")))
        val pages = chapter.paginate(context, 20, 210, 72)
        assertEquals(TextAnchor(0), pages.pageAnchor(-1))
        assertEquals(pages.pageAnchor(pages.lastIndex), pages.pageAnchor(Int.MAX_VALUE))
        assertEquals(0, pages.pageFor(TextAnchor(Int.MIN_VALUE)))
        assertEquals(pages.lastIndex, pages.pageFor(TextAnchor(Int.MAX_VALUE)))
        val scroll = chapter.scroll(210, 24, 20)
        assertEquals(0, scroll.scrollFor(TextAnchor(-1)))
        assertEquals(scroll.lastY, scroll.scrollFor(TextAnchor(Int.MAX_VALUE, Int.MAX_VALUE)))
        assertEquals(0, scroll.scrollFor(TextAnchor(0, Int.MIN_VALUE)))
        for (y in 0..scroll.lastY) scroll.capture(y)
    }
}
