package io.github.lumi.viewer

import android.animation.ValueAnimator
import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.text.Selection
import android.text.Spannable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
class PageTurnTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val steps = mutableListOf<Int>()
    private fun idle(ms: Long) {
        repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS) }
    }

    private fun withPage(test: (FrameLayout, View) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            val body = FrameLayout(controller.get())
            controller.get().setContentView(body)
            val first = View(body.context)
            body.showPage(first, 0, TurnEffect.NONE)
            idle(50)
            assertTrue(first.width > 0)
            test(body, first)
        }
    }

    private fun assertResting(view: View) {
        assertEquals(1f, view.alpha, 0.001f)
        assertEquals(0f, view.translationX, 0.001f)
    }

    @Test fun slidesBothWaysAndCleansUpInterruptedTransitions() = withPage { body, first ->
        val second = View(body.context)
        body.showPage(second, 1, TurnEffect.SLIDE)
        assertEquals(1, body.childCount)
        assertSame(second, body.getChildAt(0))
        assertTrue(second.translationX > 0f)
        idle(48)
        assertTrue("slide: ${first.translationX} / ${second.translationX}", first.translationX < 0f)
        val third = View(body.context)
        body.showPage(third, -1, TurnEffect.SLIDE)
        assertNull(first.parent)
        assertResting(first)
        assertTrue(third.translationX < 0f)
        idle(400)
        assertNull(second.parent)
        assertResting(second)
        assertResting(third)
        assertSame(third, body.getChildAt(0))
    }

    @Test fun crossFadeCanBeCancelledOrReplacedImmediately() = withPage { body, first ->
        val next = View(body.context)
        body.showPage(next, 1, TurnEffect.FADE)
        idle(48)
        assertTrue("fade: ${first.alpha} / ${next.alpha}", next.alpha > 0f && next.alpha < 1f)
        assertEquals(1f, next.alpha + first.alpha, 0.001f)
        next.animate().cancel()
        assertNull(first.parent)
        assertResting(first)
        assertResting(next)
        body.showPage(first, -1, TurnEffect.FADE)
        body.showPage(next, 0, TurnEffect.SLIDE)
        idle(400)
        assertNull(first.parent)
        assertResting(first)
        assertResting(next)
        assertSame(next, body.getChildAt(0))
        assertEquals(1, body.childCount)
    }

    @Test fun bypassesAnimationsForZeroDirectionNoneOrDisabledSystemMotion() = withPage { body, first ->
        val next = View(body.context)
        body.showPage(next, 0, TurnEffect.FADE)
        assertNull(first.parent)
        assertResting(next)
        idle(48)
        body.showPage(first, 1, TurnEffect.NONE)
        assertNull(next.parent)
        assertResting(first)
        idle(48)
        val oldScale = ValueAnimator.getDurationScale()
        val setScale = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
        try {
            setScale.invoke(null, 0f)
            assertFalse(ValueAnimator.areAnimatorsEnabled())
            body.showPage(next, -1, TurnEffect.SLIDE)
            assertNull(first.parent)
            assertResting(next)
        } finally {
            setScale.invoke(null, oldScale)
        }
    }

    private fun frame(child: View = View(context)) = TextPageFrame(context) { steps.add(it) }.apply {
        addView(child)
        measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        layout(0, 0, 400, 600)
    }

    private fun TextPageFrame.touch(
        x: Float, end: Float = x, y: Float = 200f, duration: Long = 100L,
        cancel: Boolean = false, secondFinger: Boolean = false
    ) {
        val time = SystemClock.uptimeMillis()
        fun send(action: Int, t: Long, px: Float, py: Float) {
            val event = MotionEvent.obtain(time, time + t, action, px, py, 0)
            dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0, x, 200f)
        if (secondFinger) {
            val fingers = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i } }
            val coords = Array(2) { i -> MotionEvent.PointerCoords().apply { this.x = x + i * 30; this.y = 200f } }
            for (action in listOf(MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP)) {
                val event = MotionEvent.obtain(time, time + 10, action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    2, fingers, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
                dispatchTouchEvent(event)
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_MOVE, duration / 2, end, y)
        send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, duration, end, y)
    }

    @Test fun turnsOnEdgeTapsOrHorizontalSwipesOverSelectableText() {
        val page = frame(TextView(context).apply {
            setTextIsSelectable(true)
            text = "책장을 넘깁니다"
        })
        page.touch(20f)
        page.touch(200f)
        page.touch(380f)
        page.touch(240f, 100f)
        page.touch(120f, 220f)
        assertEquals(listOf(-1, 1, 1, -1), steps)
    }

    @Test fun preservesSelectionAndIgnoresOtherGestures() {
        val text = TextView(context).apply {
            setTextIsSelectable(true)
            text = "두 손가락"
        }
        val page = frame(text)
        page.touch(20f, duration = ViewConfiguration.getLongPressTimeout() + 20L)
        page.touch(10f, 200f, y = 500f)
        page.touch(40f, 300f, cancel = true)
        page.touch(340f, 50f, secondFinger = true)
        assertEquals(emptyList<Int>(), steps)
        Selection.setSelection(text.text as Spannable, 0, 1)
        assertTrue(text.hasSelection())
        page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(emptyList<Int>(), steps)
        Selection.setSelection(text.text as Spannable, 0, 1)
        page.touch(10f)
        assertEquals(emptyList<Int>(), steps)
    }

    @Test fun acceptsArrowAndPageKeysOnlyOncePerPress() {
        val page = frame()
        for (key in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP)) {
            assertTrue(page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            page.dispatchKeyEvent(KeyEvent(0L, 1L, KeyEvent.ACTION_DOWN, key, 1))
            assertTrue(page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
        }
        assertEquals(listOf(1, -1, 1, -1), steps)
    }
}
