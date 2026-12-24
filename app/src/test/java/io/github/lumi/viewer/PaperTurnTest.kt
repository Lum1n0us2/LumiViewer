package io.github.lumi.viewer

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperTurnTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun View.place() {
        measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        layout(0, 0, 400, 600)
    }

    private fun page(color: Int) = View(app).apply { setBackgroundColor(color) }
    private fun spread(left: Int, right: Int) = FacingPages(app).apply {
        for (color in listOf(left, right))
            addView(page(color), LinearLayout.LayoutParams(0, -1, 1f))
    }

    private fun frame(old: View, new: View, direction: Int, fraction: Float): Bitmap {
        old.place()
        new.place()
        val paper = checkNotNull(PaperTurn.capture(old, new, direction))
        paper.place()
        val result = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        new.draw(canvas)
        paper.drawFrame(canvas, fraction)
        return result
    }

    @Test fun singleSheetUncoversTheCorrectSideAndCastsAGradualShadow() {
        for (direction in listOf(1, -1)) {
            val old = page(Color.RED)
            val new = page(Color.WHITE)
            val start = frame(old, new, direction, 0f)
            val middle = frame(old, new, direction, 0.5f)
            val end = frame(old, new, direction, 1f)
            fun pixel(x: Int) = middle.getPixel(if (direction == 1) x else 399 - x, 300)
            assertEquals(Color.RED, start.getPixel(200, 300))
            assertEquals(Color.RED, pixel(100))
            assertEquals(Color.WHITE, pixel(380))
            val shadow = (260..330).map { Color.green(pixel(it)) }.filter { it in 1..254 }
            assertTrue(shadow.distinct().size > 10)
            assertTrue(shadow.last() > shadow.first())
            assertEquals(Color.WHITE, end.getPixel(200, 300))
        }
    }

    @Test fun aPrintedLineBendsAndTheBindingStaysFixed() {
        val old = object : View(app) {
            override fun onDraw(canvas: Canvas) {
                canvas.drawColor(Color.WHITE)
                canvas.drawRect(0f, 50f, 400f, 54f, Paint().apply { color = Color.BLACK })
            }
        }
        val image = frame(old, page(Color.BLUE), 1, 0.38f)
        fun lineAt(x: Int) = (0..65).first { Color.red(image.getPixel(x, it)) < 70 }
        assertTrue(lineAt(95) < lineAt(1) - 3)
        assertTrue(lineAt(95) < lineAt(275) - 3)
        assertTrue(lineAt(95) >= 32)
    }

    @Test fun spreadShowsFrontAndBackInReadingOrderInBothDirections() {
        val one = spread(Color.RED, Color.GREEN)
        val two = spread(Color.BLUE, Color.YELLOW)
        fun samples(image: Bitmap) = listOf(18, 120, 280, 382).map { image.getPixel(it, 300) }
        val front = listOf(Color.RED, Color.RED, Color.GREEN, Color.YELLOW)
        val back = listOf(Color.RED, Color.BLUE, Color.YELLOW, Color.YELLOW)
        assertEquals(front, samples(frame(one, two, 1, 0.25f)))
        assertEquals(back, samples(frame(one, two, 1, 0.75f)))
        assertEquals(back, samples(frame(two, one, -1, 0.25f)))
        assertEquals(front, samples(frame(two, one, -1, 0.75f)))
    }

    @Test fun singleLastPageDoesNotHaveAnArtificialBinding() {
        val image = frame(spread(Color.RED, Color.GREEN), page(Color.BLUE), 1, 0.5f)
        assertEquals(Color.GREEN, image.getPixel(190, 300))
        assertEquals(Color.BLUE, image.getPixel(390, 300))
    }

    @Test fun replacingContentMidTurnRemovesTheOldOverlay() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            fun waitFrames(count: Int) = repeat(count) {
                shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            }
            val host = FrameLayout(controller.get())
            controller.get().setContentView(host)
            fun visibleColor(): Int {
                val capture = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                host.draw(Canvas(capture))
                return capture.getPixel(host.width / 3, host.height / 2)
            }
            host.showPage(page(Color.RED), 0, TurnEffect.PAPER)
            waitFrames(3)
            host.showPage(page(Color.GREEN), 1, TurnEffect.PAPER)
            waitFrames(5)
            assertEquals(Color.RED, visibleColor())
            val final = page(Color.BLUE)
            host.showPage(final, -1, TurnEffect.PAPER)
            waitFrames(3)
            assertEquals(Color.GREEN, visibleColor())
            waitFrames(32)
            assertEquals(Color.BLUE, visibleColor())
            assertEquals(1, host.childCount)
            assertSame(final, host.getChildAt(0))
            host.showPage(page(Color.RED), 1, TurnEffect.PAPER)
            waitFrames(3)
            host.showPage(page(Color.YELLOW), 0, TurnEffect.NONE)
            waitFrames(2)
            assertEquals(Color.YELLOW, visibleColor())
        }
    }
}
