package io.github.lumi.viewer

import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ScrollView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
class PageInputTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val surface = PaperSurface(app)
    private val steps = mutableListOf<Int>()

    private fun display(page: View) {
        surface.showPage(page, 0, TurnEffect.NONE)
        surface.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        surface.layout(0, 0, 600, 400)
    }

    private fun touch(x: Float, end: Float = x, endY: Float = 200f) {
        val down = SystemClock.uptimeMillis()
        val main = shadowOf(Looper.getMainLooper())
        fun send(action: Int, px: Float, py: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, px, py, 0)
            surface.dispatchTouchEvent(event)
            event.recycle()
            main.idleFor(32, TimeUnit.MILLISECONDS)
        }
        send(MotionEvent.ACTION_DOWN, x, 200f)
        if (end != x || endY != 200f) send(MotionEvent.ACTION_MOVE, end, endY)
        send(MotionEvent.ACTION_UP, end, endY)
        main.idleFor(ViewConfiguration.getDoubleTapTimeout() + 1L, TimeUnit.MILLISECONDS)
    }

    private fun checkModes() {
        assertEquals(PageInput.BOTH, surface.pageInput)
        for ((mode, expected) in mapOf(
            PageInput.TAP to listOf(1),
            PageInput.DRAG to listOf(-1),
            PageInput.BOTH to listOf(1, -1),
            PageInput.VOLUME to emptyList()
        )) {
            surface.pageInput = mode
            steps.clear()
            touch(560f)
            touch(40f, 450f)
            assertEquals(mode.name, expected, steps)
        }
    }

    private fun checkReversedEdges() {
        surface.pageInput = PageInput.BOTH
        surface.reverseTaps = true
        steps.clear()
        touch(40f)
        touch(560f)
        assertEquals(listOf(1, -1), steps)
        steps.clear()
    }

    @Test fun pagedTextRespectsModeForPaperPreviewAndRegularTurnsButKeepsArrowKeys() {
        val page = TextPageFrame(app) { steps += it }
        display(page)
        val previews = mutableListOf<Int>()
        surface.prepare = { direction, _ ->
            previews += direction
            false // A declined preview leaves the ordinary swipe handler in charge.
        }
        checkModes()
        assertEquals(listOf(-1, -1), previews)
        checkReversedEdges()
        touch(40f, 450f)
        assertEquals(listOf(-1), steps)
        assertEquals(listOf(-1, -1, -1), previews)
        steps.clear()
        surface.pageInput = PageInput.VOLUME
        touch(40f)
        page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(listOf(1), steps)
    }

    @Test fun imageSpreadsUseTheCurrentModeOnBothPagesAndKeepCenterTaps() {
        val pages = List(2) { Result.success(object : ColorDrawable() {
            override fun getIntrinsicWidth() = 300
            override fun getIntrinsicHeight() = 400
        }) }
        var toggles = 0
        display(spreadView(app, pages, { "book.zip" }, 0, onPage = { steps += it },
            errorView = { throw it }, onToggle = { toggles++ }))
        checkModes()
        checkReversedEdges()
        assertEquals(0, toggles)
        surface.pageInput = PageInput.VOLUME
        touch(330f)
        assertEquals(1, toggles)
        assertTrue(steps.isEmpty())
    }

    @Test fun scrollTextRestrictsEdgeTapsButKeepsVerticalScrolling() {
        val scroll = ScrollView(app).apply { addView(View(app).apply { minimumHeight = 1600 }) }
        display(scroll)
        surface.onCenterTap = {}
        surface.onScrollPageTap = { steps += it }
        for (mode in listOf(PageInput.TAP, PageInput.BOTH, PageInput.DRAG, PageInput.VOLUME)) {
            surface.pageInput = mode
            touch(560f)
        }
        assertEquals(listOf(1, 1), steps)
        touch(300f, endY = 30f)
        assertTrue(scroll.scrollY > 0)
        assertEquals(listOf(1, 1), steps)
        checkReversedEdges()
    }
}
