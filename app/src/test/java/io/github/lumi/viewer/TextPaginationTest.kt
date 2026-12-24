package io.github.lumi.viewer

import android.graphics.Bitmap
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "mdpi")
class TextPaginationTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Lumi)

    @Test fun koreanTextAndHardBreaksSurviveNarrowAndLandscapePages() {
        val text = "내일은 비가 온다.\r\n\n" + "책장을 넘기며 읽는 문장 𠀀. ".repeat(32) +
            "\n" + "아주긴단어".repeat(38) + "\n끝.\n"
        val chapter = ReadingChapter(listOf(ReadingBlock.Text(text)))
        for ((width, height, font) in listOf(Triple(232, 380, 30), Triple(720, 188, 36), Triple(360, 512, 16))) {
            val task = FutureTask { chapter.paginate(context, font, width, height) }
            Thread(task).start()
            val pages = task.get(20, TimeUnit.SECONDS)
            assertTrue(pages.size > 1)
            val displayed = pages.joinToString("") {
                val view = it.render(width, height, font).getChildAt(0) as TextView
                assertFalse(view.text.last().isHighSurrogate())
                view.text.toString()
            }
            assertEquals(text, displayed)
        }
    }

    @Test fun headingAndEmphasisAreClippedToTheirOwnPageRanges() {
        val text = "소설의 첫 장\n" + "새벽 강변에 안개가 걷히고 있었다. ".repeat(24)
        val emphasis = ReadingStyle(11, text.length - 3, "em")
        val styled = ReadingBlock.Text(text, listOf(ReadingStyle(0, 7, "h1"), emphasis))
        val pages = ReadingChapter(listOf(styled)).paginate(context, 22, 320, 260)
        assertTrue(pages.size > 2)
        var offset = 0
        for (page in pages) {
            val content = (page.render(320, 260, 22).getChildAt(0) as TextView).text as Spanned
            val headings = content.getSpans(0, content.length, RelativeSizeSpan::class.java)
            assertEquals(if (offset == 0) 1 else 0, headings.size)
            val styles = content.getSpans(0, content.length, StyleSpan::class.java)
            val italic = styles.single { it.style == android.graphics.Typeface.ITALIC }
            assertEquals(maxOf(0, emphasis.start - offset), content.getSpanStart(italic))
            assertEquals(minOf(content.length, emphasis.end - offset), content.getSpanEnd(italic))
            offset += content.length
        }
        assertEquals(text.length, offset)
    }

    @Test fun illustrationsStayInReadingOrderAndFitTheAvailableHeight() {
        val portrait = ReadingBlock.Picture(Bitmap.createBitmap(450, 1200, Bitmap.Config.ARGB_8888), "책 표지")
        val banner = ReadingBlock.Picture(Bitmap.createBitmap(320, 32, Bitmap.Config.ARGB_8888), "삽화")
        val blocks = listOf(ReadingBlock.Text("앞장"), portrait, ReadingBlock.Text("본문"), banner, ReadingBlock.Text("끝"))
        val pages = ReadingChapter(blocks).paginate(context, 18, 480, 264)
        assertEquals(blocks, pages.flatMap { it.blocks })
        assertEquals(3, pages.size)
        val views = pages.map { it.render(480, 264, 18) }
        val cover = views[1].getChildAt(0) as ImageView
        assertSame(portrait.bitmap, (cover.drawable as android.graphics.drawable.BitmapDrawable).bitmap)
        assertEquals("책 표지", cover.contentDescription)
        assertEquals(ImageView.ScaleType.FIT_CENTER, cover.scaleType)
        assertEquals(264 - 32, cover.height)
        assertEquals(3, views[2].childCount)
    }

    @Test fun emptyChapterHasOnePage() {
        val pages = ReadingChapter(emptyList()).paginate(context, 18, 320, 360)
        assertEquals(0, pages.single().render(320, 360, 18).childCount)
    }

    @Test @Config(sdk = [35], qualifiers = "xhdpi")
    fun oversizedHeadingFitsAShortWindow() {
        val heading = ReadingBlock.Text("다음 장", listOf(ReadingStyle(0, 4, "h1")))
        val page = ReadingChapter(listOf(heading)).paginate(context, 36, 800, 128).single()
        val view = page.render(800, 128, 36).getChildAt(0) as TextView
        assertEquals(heading.value, view.text.toString())
    }

    private fun ReadingChapter.render(width: Int, height: Int, font: Int): ViewGroup {
        val page = pageView(context, font) as ViewGroup
        page.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        page.layout(0, 0, width, height)
        val column = page.getChildAt(0) as ViewGroup
        assertTrue(column.left > 0 && column.right < width)
        for (index in 0 until column.childCount) {
            val child = column.getChildAt(index)
            assertTrue(child.top >= column.paddingTop && child.bottom <= height - column.paddingBottom)
            if (child is TextView) {
                assertTrue(child.isTextSelectable)
                assertTrue("Layout ${child.layout.height} exceeds ${child.height}px at $width x $height",
                    child.layout.height <= child.height)
            }
        }
        return column
    }
}
