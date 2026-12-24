package io.github.lumi.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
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
