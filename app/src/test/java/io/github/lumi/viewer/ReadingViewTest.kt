package io.github.lumi.viewer

import android.graphics.Bitmap
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ImageView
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
@Config(sdk = [34], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingViewTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun epubKeepsTextAndLocalImagesInOrderAndLimitsColumnWidth() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Lumi)
        val cover = ByteArrayOutputStream().apply {
            val bitmap = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, this))
        }.toByteArray()
        val html = """<h1>첫 장</h1><img src="../cover.jpg" alt="책 표지"/><p>본문</p>"""
        val chapter = ReadingBook(epub(folder.newFile(), html, cover), "epub").use { it.chapter(0) }
        val view = chapter.view(context, 16) as ViewGroup
        val column = view.getChildAt(0) as ViewGroup
        assertEquals(3, column.childCount)
        val heading = column.getChildAt(0) as TextView
        assertEquals("첫 장", heading.text.toString())
        assertEquals(context.getColor(R.color.ink), heading.currentTextColor)
        assertTrue(heading.isTextSelectable)
        val image = column.getChildAt(1) as ImageView
        assertEquals("책 표지", image.contentDescription)
        assertEquals(128, image.drawable.intrinsicHeight)
        assertEquals("본문", (column.getChildAt(2) as TextView).text.toString())
        for (width in listOf(320, 1200)) {
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            view.layout(0, 0, width, view.measuredHeight)
            assertEquals(minOf(width, 624), column.width)
            assertEquals((width - column.width) / 2, column.left)
        }
    }
}
