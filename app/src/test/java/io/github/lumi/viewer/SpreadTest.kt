package io.github.lumi.viewer

import android.graphics.Matrix
import android.graphics.drawable.Animatable
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
class SpreadTest {
    private class Page : ColorDrawable(), Animatable {
        override fun getIntrinsicWidth() = 100
        override fun getIntrinsicHeight() = 200
        private var active = false
        override fun start() { active = true }
        override fun stop() { active = false }
        override fun isRunning() = active
    }

    private val steps = mutableListOf<Int>()
    private var taps = 0

    private fun spread(first: Int, pages: List<Page>): View =
        spreadView(RuntimeEnvironment.getApplication(), pages.map { Result.success(it) }, { "만화.zip" }, first,
            onPage = { steps += it }, errorView = { throw it }, onToggle = { taps++ }).apply {
            measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
            layout(0, 0, 600, 400)
        }

    private fun ZoomView.value(index: Int) = FloatArray(9).also { imageMatrix.getValues(it) }[index]

    private fun View.drag(from: Float, to: Float) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, elapsed: Long) {
            val event = MotionEvent.obtain(down, down + elapsed, action, x, 200f, 0)
            dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, from, 0)
        send(MotionEvent.ACTION_MOVE, to, 80)
        send(MotionEvent.ACTION_UP, to, 100)
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getDoubleTapTimeout() + 1L, TimeUnit.MILLISECONDS)
    }

    @Test fun wideLandscapeWindowRequiresMultiplePagesAndAnEnabledPreference() {
        assertEquals(2, spreadSize(true, 1200, 900, 2f, 2))
        assertEquals(1, spreadSize(true, 1199, 900, 2f, 2))
        assertEquals(1, spreadSize(true, 1200, 1200, 2f, 2))
        assertEquals(1, spreadSize(true, 1200, 1600, 2f, 2))
        assertEquals(1, spreadSize(true, 1200, 900, 2f, 1))
        assertEquals(1, spreadSize(false, 1200, 900, 2f, 2))
        assertEquals(listOf(0, 0, 2, 2, 4), (0..4).map { spreadStart(it, 2) })
        assertEquals(3, spreadStart(3, 1))
    }

    @Test fun singleAndUnpairedLastPagesFillTheWindowAndStayCentered() {
        for (first in listOf(0, 4)) {
            val page = spread(first, listOf(Page())) as ZoomView
            assertEquals(600, page.width)
            assertEquals(200f, page.value(Matrix.MTRANS_X), 0.01f)
            assertEquals("만화.zip, ${first + 1}페이지", page.contentDescription)
            page.drag(500f, 80f)
        }
        assertEquals(listOf(1, 1), steps)
    }

    @Test fun portraitPagesMeetAtTheSpineAndAnimateWhileVisible() {
        val pages = listOf(Page(), Page())
        val pair = spread(2, pages) as ViewGroup
        val left = pair.getChildAt(0) as ZoomView
        val right = pair.getChildAt(1) as ZoomView
        assertEquals(300, left.width)
        assertEquals(300, right.width)
        assertEquals(300, right.left)
        assertEquals(100f, left.value(Matrix.MTRANS_X), 0.01f)
        assertEquals(0f, right.value(Matrix.MTRANS_X), 0.01f)
        assertEquals("만화.zip, 3페이지", left.contentDescription)
        assertEquals("만화.zip, 4페이지", right.contentDescription)
        left.onVisibilityAggregated(true)
        right.onVisibilityAggregated(true)
        assertTrue(pages.all { it.isRunning })
        left.onVisibilityAggregated(false)
        assertFalse(pages[0].isRunning)
        assertTrue(pages[1].isRunning)
        right.onVisibilityAggregated(false)
    }

    @Test fun eachHalfCanToggleOrSwipeAndZoomPansOnlyTheSelectedPage() {
        val pair = spread(0, listOf(Page(), Page())) as ViewGroup
        val left = pair.getChildAt(0) as ZoomView
        val right = pair.getChildAt(1) as ZoomView
        pair.drag(170f, 170f)
        pair.drag(450f, 450f)
        assertEquals(2, taps)
        pair.drag(150f, 450f)
        pair.drag(450f, 150f)
        left.performAccessibilityAction(android.R.id.button1, null)
        pair.drag(270f, 20f)
        assertEquals(5f, left.value(Matrix.MSCALE_X), 0.01f)
        assertEquals(-200f, left.value(Matrix.MTRANS_X), 0.01f)
        assertEquals(2f, right.value(Matrix.MSCALE_X), 0.01f)
        assertEquals(listOf(-1, 1), steps)
        left.performAccessibilityAction(android.R.id.button1, null)
        assertEquals(100f, left.value(Matrix.MTRANS_X), 0.01f)
    }

    @Test fun twoBitmapsShareOneScreenPixelBudgetForPdfAndImages() {
        val budget = minOf(6_000_000L, Runtime.getRuntime().maxMemory() / 32)
        for (vector in listOf(true, false)) {
            val side = if (vector) 612 else 16000
            val (w, h) = renderSize(side, side, 4096, 4096, vector, pagesPerScreen = 2)
            assertTrue(w.toLong() * h * 2 <= budget)
            val (fullW, fullH) = renderSize(side, side, 4096, 4096, vector)
            assertTrue(fullW.toLong() * fullH > budget / 2)
        }
    }
}
