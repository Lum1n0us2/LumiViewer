package io.github.lumi.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperSurfaceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val surface = PaperSurface(app)
    private val old = View(app).apply { setBackgroundColor(Color.RED) }
    private val incoming = View(app).apply { setBackgroundColor(Color.BLUE) }
    private var requests = 0
    private var commits = 0
    private var down = 0L

    @Before fun setUp() {
        surface.prepare = { _, ready ->
            requests++
            ready(PagePreview(incoming) { commits++ })
            true
        }
        setPage(old)
    }

    private fun setPage(view: View) {
        surface.showPage(view, 0, TurnEffect.NONE)
        surface.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        surface.layout(0, 0, 400, 600)
    }

    private fun send(action: Int, x: Int, ms: Long = 0, y: Int = 300) {
        if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(down, down + ms, action, x.toFloat(), y.toFloat(), 0)
        surface.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun render() = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888).apply {
        surface.draw(Canvas(this))
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)

    private fun spread(left: Int, right: Int) = FacingPages(app).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        for (color in listOf(left, right)) {
            addView(View(app).apply { setBackgroundColor(color) }, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    // The fold changes brightness. Hue identifies which of the four pages is visible.
    private fun Bitmap.assertPage(x: Int, color: Int) {
        val pixel = getPixel(x, height / 2)
        val expected = FloatArray(3)
        val actual = FloatArray(3)
        Color.colorToHSV(color, expected)
        Color.colorToHSV(pixel, actual)
        val difference = abs(expected[0] - actual[0])
        assertTrue("At x=$x expected hue ${expected[0]}, got ${actual.toList()}",
            actual[1] > 0.2f && minOf(difference, 360f - difference) < 15f)
    }

    @Test fun draggingForwardCarriesTheRightPageAcrossTheSpine() = checkSpreadDrag(1)

    @Test fun draggingBackwardCarriesTheLeftPageAcrossTheSpine() = checkSpreadDrag(-1)

    private fun checkSpreadDrag(direction: Int) {
        val current = spread(Color.RED, Color.GREEN)
        val target = spread(Color.BLUE, Color.YELLOW)
        setPage(current)
        val resting = render()
        surface.prepare = { requested, ready ->
            assertEquals(direction, requested)
            requests++
            ready(PagePreview(target) {
                commits++
                setPage(target)
            })
            true
        }

        // Mirror x positions around the spine when moving to the previous spread.
        fun x(percent: Int) = surface.width * (if (direction > 0) percent else 100 - percent) / 100
        val stationary = if (direction > 0) Color.RED else Color.GREEN
        val turning = if (direction > 0) Color.GREEN else Color.RED
        val revealedNearSpine = if (direction > 0) Color.BLUE else Color.YELLOW
        val revealedOutside = if (direction > 0) Color.YELLOW else Color.BLUE

        send(MotionEvent.ACTION_DOWN, x(95))
        send(MotionEvent.ACTION_MOVE, x(50), 100)
        val halfway = render()
        halfway.assertPage(x(20), stationary)
        halfway.assertPage(x(36), turning)
        halfway.assertPage(x(48), turning)
        halfway.assertPage(x(52), revealedOutside)
        idle()
        assertTrue(halfway.sameAs(render()))

        send(MotionEvent.ACTION_MOVE, x(40), 1200)
        val crossed = render()
        crossed.assertPage(x(14), stationary)
        crossed.assertPage(x(29), turning)
        crossed.assertPage(x(38), turning)
        crossed.assertPage(x(42), revealedNearSpine)
        crossed.assertPage(x(47), revealedNearSpine)
        crossed.assertPage(x(80), revealedOutside)
        idle()
        assertTrue(crossed.sameAs(render()))
        send(MotionEvent.ACTION_MOVE, x(50), 2300)
        assertTrue(halfway.sameAs(render()))
        assertSame(current, surface.getChildAt(0))
        assertEquals(0, commits)
        send(MotionEvent.ACTION_CANCEL, x(50), 2400)
        idle()
        assertTrue(resting.sameAs(render()))
        assertEquals(1, requests)
        assertEquals(0, commits)

        send(MotionEvent.ACTION_DOWN, x(95))
        send(MotionEvent.ACTION_MOVE, x(40), 100)
        assertTrue(crossed.sameAs(render()))
        assertEquals(0, commits)
        send(MotionEvent.ACTION_UP, x(40), 200)
        idle()
        assertEquals(2, requests)
        assertEquals(1, commits)
        assertSame(target, surface.getChildAt(0))
        render().apply {
            assertPage(100, Color.BLUE)
            assertPage(300, Color.YELLOW)
        }
    }

    @Test fun paperTracksTheFingerHoldsStillAndReversesWithoutCommitting() {
        send(MotionEvent.ACTION_DOWN, 390)
        for ((i, x) in listOf(320, 180, 52, 235, 330).withIndex()) {
            send(MotionEvent.ACTION_MOVE, x, (i + 1) * 1000L)
            val image = render()
            assertTrue(Color.red(image.getPixel(x - 1, 300)) > 150)
            assertTrue(Color.blue(image.getPixel(x + 1, 300)) > 110)
            idle()
            assertTrue(image.sameAs(render()))
            assertEquals(0, commits)
        }
        send(MotionEvent.ACTION_UP, 330, 5400)
        idle()
        assertEquals(1, requests)
        assertEquals(0, commits)
        assertEquals(Color.RED, render().getPixel(350, 300))
    }

    @Test fun aQuickFlickCanAdvanceLessThanThirtyPercentOfTheWidth() {
        send(MotionEvent.ACTION_DOWN, 380)
        send(MotionEvent.ACTION_MOVE, 350, 15)
        send(MotionEvent.ACTION_MOVE, 320, 30)
        send(MotionEvent.ACTION_UP, 290, 45)
        idle()
        assertEquals(1, commits)
    }

    @Test fun verticalScrollAndZoomedPanningDoNotLiftASheet() {
        send(MotionEvent.ACTION_DOWN, 360)
        send(MotionEvent.ACTION_MOVE, 355, 20, 160)
        send(MotionEvent.ACTION_MOVE, 40, 60, 170)
        send(MotionEvent.ACTION_UP, 40, 100, 170)
        val zoom = ZoomView(app).apply { setImageDrawable(ColorDrawable(Color.RED)) }
        setPage(zoom)
        zoom.performAccessibilityAction(android.R.id.button1, null)
        assertFalse(zoom.canTurnPage)
        send(MotionEvent.ACTION_DOWN, 390)
        send(MotionEvent.ACTION_MOVE, 80, 80)
        send(MotionEvent.ACTION_UP, 20, 100)
        idle()
        assertEquals(0, requests)
        assertEquals(0, commits)
    }

    @Test fun delayedImageFromCancelledGestureCannotReplaceNewPage() {
        lateinit var deliver: (PagePreview) -> Unit
        surface.prepare = { _, ready -> deliver = ready; true }
        send(MotionEvent.ACTION_DOWN, 380)
        send(MotionEvent.ACTION_MOVE, 185, 300)
        send(MotionEvent.ACTION_CANCEL, 185, 320)
        deliver(PagePreview(incoming) { commits++ })
        idle()
        assertEquals(Color.RED, render().getPixel(370, 300))
        assertEquals(0, commits)
    }
}
