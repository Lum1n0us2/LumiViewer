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

    @Test fun singlePageFoldsAndUnfoldsFromTheLeftWithAGradualShadow() {
        for (direction in listOf(1, -1)) {
            val old = page(Color.RED)
            val new = page(Color.WHITE)
            val start = frame(old, new, direction, 0f)
            val middle = frame(old, new, direction, 0.5f)
            val end = frame(old, new, direction, 1f)
            fun pixel(x: Int) = middle.getPixel(x, 300)
            assertEquals(Color.RED, start.getPixel(200, 300))
            assertEquals(if (direction > 0) Color.RED else Color.WHITE, pixel(100))
            assertEquals(if (direction > 0) Color.WHITE else Color.RED, pixel(380))
            val shadow = (200..260).map { Color.red(pixel(it)) }.filter { it in 1..254 }
            assertTrue(shadow.distinct().size > 10)
            assertTrue(shadow.last() > shadow.first())
            assertEquals(Color.WHITE, end.getPixel(200, 300))
        }
    }

    @Test fun singlePageDragTracksBothDirections() {
        checkDrag(page(Color.RED), page(Color.BLUE))
    }

    @Test fun spreadDragTracksBothDirectionsThroughTheSpine() {
        checkDrag(spread(Color.RED, Color.RED), spread(Color.BLUE, Color.BLUE))
    }

    private fun checkDrag(old: View, new: View) {
        old.place()
        new.place()
        val result = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        fun isOld(x: Int): Boolean {
            val color = result.getPixel(x, 300)
            return Color.red(color) > Color.blue(color)
        }
        for (direction in listOf(1, -1)) {
            val sheet = checkNotNull(PaperTurn.capture(old, new, direction))
            sheet.layout(0, 0, 400, 600)
            for (percent in listOf(0, 20, 40, 50, 60, 80, 100, 60, 20, 0)) {
                new.draw(canvas)
                sheet.drawFrame(canvas, percent / 100f)
                val edge = (if (direction > 0) 100 - percent else percent) * 4
                val message = "direction=$direction, percent=$percent, edge=$edge"
                if (edge > 0) assertEquals(message, direction > 0, isOld(edge - 1))
                if (edge < 400) assertEquals(message, direction < 0, isOld(edge))
            }
        }
    }

    @Test fun aPrintedLineBendsAndTheBindingStaysFixed() {
        val old = object : View(app) {
            override fun onDraw(canvas: Canvas) {
                canvas.drawColor(Color.WHITE)
                canvas.drawRect(0f, 50f, 400f, 54f, Paint().apply { color = Color.BLACK })
            }
        }
        for (image in listOf(frame(old, page(Color.BLUE), 1, 0.38f), frame(page(Color.BLUE), old, -1, 0.62f))) {
            fun lineAt(x: Int) = (0..65).first { Color.red(image.getPixel(x, it)) < 70 }
            assertTrue(lineAt(95) < lineAt(1) - 3)
            assertTrue(lineAt(95) < lineAt(239) - 3)
            assertTrue(lineAt(95) >= 32)
        }
    }

    @Test fun automaticSpreadTurnsKeepThePrintedFaceAcrossTheSpine() {
        val one = spread(Color.RED, Color.GREEN)
        val two = spread(Color.BLUE, Color.YELLOW)
        // Sample outside the moving shadows, including both sides of the spine.
        fun samples(image: Bitmap) = listOf(18, 140, 260, 382).map { image.getPixel(it, 300) }
        val front = listOf(Color.RED, Color.RED, Color.GREEN, Color.YELLOW)
        val back = listOf(Color.RED, Color.BLUE, Color.YELLOW, Color.YELLOW)
        assertEquals(front, samples(frame(one, two, 1, 0.25f)))
        assertEquals(listOf(Color.RED, Color.GREEN, Color.YELLOW, Color.YELLOW),
            samples(frame(one, two, 1, 0.5f)))
        assertEquals(back, samples(frame(one, two, 1, 0.75f)))
        assertEquals(back, samples(frame(two, one, -1, 0.25f)))
        assertEquals(listOf(Color.RED, Color.RED, Color.BLUE, Color.YELLOW),
            samples(frame(two, one, -1, 0.5f)))
        assertEquals(front, samples(frame(two, one, -1, 0.75f)))
    }

    @Test fun spreadPrintBendsWithoutShrinkingAtTheFreeEdgeAndCastsAShadowPastIt() {
        val ink = Paint().apply { color = Color.BLACK }
        val old = spread(Color.RED, Color.WHITE)
        old.removeViewAt(1)
        old.addView(object : View(app) {
            override fun onDraw(canvas: Canvas) {
                canvas.drawColor(Color.WHITE)
                canvas.drawRect(0f, 50f, width.toFloat(), 55f, ink)
                canvas.drawRect(width - 22f, 260f, width - 12f, 340f, ink)
            }
        }, LinearLayout.LayoutParams(0, -1, 1f))
        val target = spread(Color.WHITE, Color.WHITE)
        for (edge in listOf(240, 202, 200, 198, 160, 120)) {
            val image = frame(old, target, 1, 1f - edge / 400f)
            fun lineAt(x: Int) = (0..60).first { Color.red(image.getPixel(x, it)) < 80 }
            assertTrue(lineAt(edge - 30) < lineAt(edge - 2) - 5)
            val marker = (edge - 26 until edge).filter { Color.red(image.getPixel(it, 300)) < 80 }
            assertTrue(marker.first() in edge - 23..edge - 21)
            assertTrue(marker.size in 9..11)
            val shadow = (edge..edge + 25).map { Color.red(image.getPixel(it, 300)) }
            assertTrue(shadow.distinct().size > 10)
            assertTrue(shadow.zipWithNext().all { (near, far) -> near <= far })
            assertEquals(255, shadow.last())
        }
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
