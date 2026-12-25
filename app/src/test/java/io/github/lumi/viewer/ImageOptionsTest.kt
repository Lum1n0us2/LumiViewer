package io.github.lumi.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageOptionsTest {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val steps = mutableListOf<Int>()

    private fun page(w: Int, h: Int, fit: ImageFit): ZoomView {
        val image = object : ColorDrawable() {
            override fun getIntrinsicWidth() = w
            override fun getIntrinsicHeight() = h
        }
        return (spreadView(app, listOf(Result.success(image)), { "cover" }, 0,
            { steps += it }, { throw it }, {}, fit) as ZoomView).apply { layout(0, 0, 400, 400) }
    }

    private fun ZoomView.assertTransform(scale: Float, x: Float, y: Float) {
        val matrix = FloatArray(9).also { imageMatrix.getValues(it) }
        assertEquals(scale, matrix[Matrix.MSCALE_X], 0.01f)
        assertEquals(scale, matrix[Matrix.MSCALE_Y], 0.01f)
        assertEquals(x, matrix[Matrix.MTRANS_X], 0.01f)
        assertEquals(y, matrix[Matrix.MTRANS_Y], 0.01f)
    }

    private fun View.touch(x: Float, y: Float, endX: Float = x, endY: Float = y) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, px: Float, py: Float, elapsed: Long) {
            val event = MotionEvent.obtain(down, down + elapsed, action, px, py, 0)
            dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, x, y, 0)
        send(MotionEvent.ACTION_MOVE, endX, endY, 50)
        send(MotionEvent.ACTION_UP, endX, endY, 100)
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getDoubleTapTimeout() + 1L, TimeUnit.MILLISECONDS)
    }

    @Test fun widthStartsAtTopWhileFillCentersAndFitShowsWholePage() {
        val page = page(200, 300, ImageFit.WIDTH)
        page.assertTransform(2f, 0f, 0f)
        page.fitMode = ImageFit.FILL
        page.assertTransform(2f, 0f, -100f)
        page.fitMode = ImageFit.FIT
        page.assertTransform(4f / 3, 200f / 3, 0f)
        page.fitMode = ImageFit.AUTO
        page.assertTransform(4f / 3, 200f / 3, 0f)
    }

    @Test fun autoFitsLongStripsToWidthAndPermitsVerticalPanAndHorizontalPageTurns() {
        val page = page(100, 500, ImageFit.AUTO)
        page.assertTransform(4f, 0f, 0f)
        page.touch(200f, 300f, 200f, 100f)
        page.assertTransform(4f, 0f, -200f)
        page.touch(350f, 150f, 50f, 150f)
        assertEquals(listOf(1), steps)
        page.fitMode = ImageFit.FIT
        page.assertTransform(0.8f, 160f, 0f)
    }

    @Test fun heightReservesHorizontalDragForPanButStillAllowsAnEdgeTap() {
        val page = page(400, 200, ImageFit.HEIGHT)
        page.assertTransform(2f, -200f, 0f)
        assertFalse(page.canSwipePage())
        page.touch(350f, 200f, 50f, 200f)
        page.assertTransform(2f, -400f, 0f)
        assertTrue(steps.isEmpty())
        page.touch(360f, 200f)
        assertEquals(listOf(1), steps)
    }

    @Test fun dragOnlyPansToTheLimitBeforeRequestingAPaperTurnInThatDirection() {
        val page = page(400, 200, ImageFit.HEIGHT)
        val previews = mutableListOf<Int>()
        val surface = PaperSurface(app).apply {
            pageInput = PageInput.DRAG
            showPage(page, 0, TurnEffect.NONE)
            prepare = { direction, _ -> previews += direction; false }
            val exact = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
            measure(exact, exact)
            layout(0, 0, 400, 400)
        }
        surface.touch(350f, 200f, 50f, 200f)
        assertTrue(previews.isEmpty())
        assertTrue(steps.isEmpty())
        assertTrue(page.canSwipePage(1))
        assertFalse(page.canSwipePage(-1))
        surface.touch(350f, 200f, 50f, 200f)
        assertEquals(listOf(1), previews)
        assertEquals(listOf(1), steps)
        surface.touch(50f, 200f, 350f, 200f)
        page.assertTransform(2f, -100f, 0f)
        assertEquals(listOf(1), previews)
        assertEquals(listOf(1), steps)
    }

    @Test fun folderOrdersKeepTheChosenImageAndShuffleIsRepeatable() {
        mountTestVolume(files.root)
        setAccess(true)
        val names = listOf("1.jpg", "2.jpg", "3.jpg", "4.jpg", "10.jpg")
        names.forEach { files.newFile(it) }
        files.newFile("5.txt")
        val folder = Uri.parse("lumi://primary")
        val uri = Uri.parse("lumi://primary/2.jpg")
        Document(app, uri).use { doc ->
            doc.open(folder, ImageOrder.DESCENDING)
            assertEquals(3, doc.initialIndex(null))
            assertEquals(names.reversed(), (0 until doc.count).map { doc.imageAt(it)?.name })
        }
        fun shuffled() = Document(app, uri).use { doc ->
            doc.open(folder, ImageOrder.RANDOM, 48L)
            assertEquals(0, doc.initialIndex(null))
            assertEquals(uri, doc.imageAt(0)?.uri)
            (0 until doc.count).map { doc.sourceIndex(it) }
        }
        val order = shuffled()
        assertEquals(names.indices.toList(), order.sorted())
        assertEquals(order, shuffled())
    }

    @Test fun archiveRenderingAndResumeUseTheSameSourcePageWhenReversed() {
        mountTestVolume(files.root)
        setAccess(true)
        val colors = listOf(Color.RED, Color.BLUE, Color.GREEN)
        ZipOutputStream(files.newFile("sample.zip").outputStream()).use { zip ->
            colors.forEachIndexed { i, color ->
                zip.putNextEntry(ZipEntry("$i.png"))
                val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                image.eraseColor(color)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, zip))
                zip.closeEntry()
            }
        }
        val uri = Uri.parse("lumi://primary/sample.zip")
        val recent = Recent(uri, "sample.zip", "zip", 0, colors.size, 0f)
        Document(app, uri).use { doc ->
            doc.open(order = ImageOrder.DESCENDING)
            assertEquals(0, doc.initialIndex(null))
            assertEquals(2, doc.initialIndex(recent))
            val image = doc.renderImage(0, 16, 16, 1, software = true) as BitmapDrawable
            assertEquals(colors.last(), image.bitmap.getPixel(8, 8))
        }
        Document(app, uri).use { doc ->
            doc.open(order = ImageOrder.RANDOM, seed = 123)
            assertEquals(0, doc.initialIndex(recent.copy(index = 2)))
            for (i in colors.indices) {
                val image = doc.renderImage(i, 16, 16, 1, software = true) as BitmapDrawable
                assertEquals(colors[doc.sourceIndex(i)], image.bitmap.getPixel(8, 8))
            }
        }
    }

    @Test fun largeShufflesIncludeEveryPageExactlyOnceEvenWithAnUnevenLastGroup() {
        val count = 131_079
        val shuffled = ShuffledPages(count, 8L, count - 1)
        assertEquals(count - 1, shuffled[0])
        val seen = BooleanArray(count)
        for (i in seen.indices) {
            val source = shuffled[i]
            assertFalse(seen[source])
            seen[source] = true
        }
    }
}
