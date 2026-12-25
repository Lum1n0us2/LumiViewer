package io.github.lumi.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextSpreadTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Lumi)

    @Test fun textAndImageSpreadPreferencesAreIndependent() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            fun label(title: String) = controller.get().findViewById<View>(android.R.id.content)
                .labels().first { it.text.toString() == title }
            fun checked(title: String) = (label(title) as RadioButton).isChecked

            label("텍스트 뷰어").performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(checked("넓을 때 양면 보기"))
            assertTrue(label("종이 넘김").getGlobalVisibleRect(Rect()))
            label("페이지 넘김").performClick()
            label("한 쪽씩 보기").performClick()
            assertTrue(context.viewerOptions().paged)
            assertFalse(context.viewerOptions().textWide)
            assertTrue(context.viewerOptions().wide)
            label("그림 뷰어").performClick()
            assertTrue(checked("넓을 때 양면 보기"))
            label("한 쪽씩 보기").performClick()
            label("텍스트 뷰어").performClick()
            assertTrue(checked("한 쪽씩 보기"))
            label("넓을 때 양면 보기").performClick()
            controller.recreate()
            assertTrue(checked("넓을 때 양면 보기"))
            assertTrue(context.viewerOptions().textWide)
            assertFalse(context.viewerOptions().wide)
            label("그림 뷰어").performClick()
            assertTrue(checked("한 쪽씩 보기"))
        }
    }

    @Test fun spreadDisplaysAdjacentSelectablePagesAndACenterRule() {
        val view = spread(2, 2) as FacingPages
        assertEquals(2, view.childCount)
        for (side in 0..1) {
            val frame = view.getChildAt(side) as TextPageFrame
            assertEquals(side * 400, frame.left)
            assertEquals(400, frame.width)
            val text = frame.labels().single()
            assertTrue(text.isTextSelectable)
            assertEquals("본문 ${3 + side}", text.text.toString())
        }
        val image = Bitmap.createBitmap(800, 480, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        assertEquals(1, (398..401).count { image.getPixel(it, 240) == context.getColor(R.color.rule) })
        assertEquals("2/6장\n3–4/5쪽", context.getString(R.string.chapter_spread, 2, 6, 3, 4, 5))
    }

    @Test fun onePageAndAnUnpairedLastPageStayCentered() {
        for ((first, size) in listOf(1 to 1, 4 to 2)) {
            val single = spread(first, size) as TextPageFrame
            val text = single.labels().single()
            assertEquals("본문 ${first + 1}", text.text.toString())
            val bounds = Rect(0, 0, text.width, text.height)
            single.offsetDescendantRectToMyCoords(text, bounds)
            assertEquals(single.width / 2, bounds.centerX())
        }
    }

    @Test fun onlyTheOuterQuartersOfTheWholeSpreadTurnPages() {
        val steps = mutableListOf<Int>()
        val view = spread(0, 2) { steps.add(it) }
        for (x in listOf(150f, 350f, 450f, 650f)) {
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(100, 100L + action * 30, action, x, 220f, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        assertEquals(listOf(-1, 1), steps)
    }

    private fun spread(first: Int, size: Int, onPage: (Int) -> Unit = {}): View {
        val pages = List(5) {
            ReadingChapter(listOf(ReadingBlock.Text("본문 ${it + 1}"))).paginate(context, 18, 800 / size, 480).single()
        }
        return textSpreadView(context, pages, first, size, 18, onPage).apply {
            measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            layout(0, 0, 800, 480)
        }
    }

    private fun View.labels(): Sequence<TextView> = sequence {
        if (this@labels is TextView) yield(this@labels)
        if (this@labels is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).labels())
    }
}
