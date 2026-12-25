package io.github.lumi.viewer

import android.graphics.Matrix
import android.graphics.drawable.Animatable
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "mdpi")
class ZoomViewTest {
    private class Page : ColorDrawable(), Animatable {
        override fun getIntrinsicWidth() = 200
        override fun getIntrinsicHeight() = 100
        private var playing = false
        override fun start() { playing = true }
        override fun stop() { playing = false }
        override fun isRunning() = playing
    }

    private fun page() = ZoomView(RuntimeEnvironment.getApplication()).apply {
        setImageDrawable(Page())
        layout(0, 0, 400, 400)
    }

    private fun ZoomView.matrixValue(index: Int): Float =
        FloatArray(9).also { imageMatrix.getValues(it) }[index]

    private fun ZoomView.drag(x1: Float, x2: Float, endY: Float = 200f) {
        val time = SystemClock.uptimeMillis()
        fun send(action: Int, delay: Long, x: Float, y: Float) {
            val event = MotionEvent.obtain(time, time + delay, action, x, y, 0)
            onTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0, x1, 200f)
        send(MotionEvent.ACTION_MOVE, 80, x2, endY)
        send(MotionEvent.ACTION_UP, 100, x2, endY)
    }

    @Test fun fitsAfterResizeAndResetsZoomForNextPage() {
        val view = page()
        assertEquals(2f, view.matrixValue(Matrix.MSCALE_X), 0.001f)
        assertEquals(100f, view.matrixValue(Matrix.MTRANS_Y), 0.001f)
        view.layout(0, 0, 600, 200)
        assertEquals(100f, view.matrixValue(Matrix.MTRANS_X), 0.001f)
        view.onKeyDown(KeyEvent.KEYCODE_PLUS, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PLUS))
        assertEquals(4f, view.matrixValue(Matrix.MSCALE_X), 0.001f)
        view.setImageDrawable(Page())
        assertEquals(2f, view.matrixValue(Matrix.MSCALE_X), 0.001f)
    }

    @Test fun swipeNavigatesOnlyWhileFittedAndHorizontal() {
        val steps = mutableListOf<Int>()
        val view = page()
        view.onPage = { steps.add(it) }
        view.drag(300f, 50f)
        view.drag(50f, 300f)
        view.drag(50f, 130f, 380f)
        view.performAccessibilityAction(android.R.id.button1, null)
        view.drag(390f, 10f)
        assertEquals(-600f, view.matrixValue(Matrix.MTRANS_X), 0.01f)
        view.drag(10f, 390f)
        view.drag(10f, 390f)
        assertEquals(0f, view.matrixValue(Matrix.MTRANS_X), 0.01f)
        assertEquals(listOf(1, -1), steps)
    }

    @Test fun tappingOrActivatingThePageTogglesControls() {
        val view = page()
        var toggles = 0
        view.onToggle = { toggles++ }
        view.drag(120f, 120f)
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getDoubleTapTimeout() + 1L, TimeUnit.MILLISECONDS)
        assertEquals(1, toggles)
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(2, toggles)
    }

    @Test fun edgeTapsMoveOnceButDoubleTapZoomsAndZoomedTapsNeverTurn() {
        val view = page()
        val steps = mutableListOf<Int>()
        val main = shadowOf(Looper.getMainLooper())
        view.onPage = { steps += it }
        fun tap(x: Float) {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, 100f, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
                main.idleFor(30, TimeUnit.MILLISECONDS)
            }
        }
        fun waitForTap() = main.idleFor(ViewConfiguration.getDoubleTapTimeout() + 1L, TimeUnit.MILLISECONDS)
        tap(370f)
        waitForTap()
        tap(30f)
        waitForTap()
        assertEquals(listOf(1, -1), steps)
        tap(370f)
        main.idleFor(70, TimeUnit.MILLISECONDS)
        tap(370f)
        waitForTap()
        assertFalse(view.canTurnPage)
        tap(30f)
        waitForTap()
        assertEquals(listOf(1, -1), steps)
    }

    @Test fun animatesOnlyTheVisibleDrawable() {
        val view = page()
        val first = view.drawable as Page
        view.onVisibilityAggregated(true)
        assertTrue(first.isRunning)
        val second = Page()
        view.setImageDrawable(second)
        assertFalse(first.isRunning)
        assertTrue(second.isRunning)
        view.onVisibilityAggregated(false)
        assertFalse(second.isRunning)
    }
}
