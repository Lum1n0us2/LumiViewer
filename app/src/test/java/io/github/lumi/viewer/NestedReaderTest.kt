package io.github.lumi.viewer

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NestedReaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val uri = Uri.parse("lumi://primary/C.zip")
    private val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.CYAN, Color.MAGENTA, Color.YELLOW, Color.WHITE)

    private fun png(index: Int): ByteArray {
        // Distinct widths also identify hardware-backed pages without reading their pixels.
        val image = Bitmap.createBitmap(40 + index, 60, Bitmap.Config.ARGB_8888)
        image.eraseColor(colors[index])
        val bytes = ByteArrayOutputStream()
        check(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        return bytes.toByteArray()
    }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for ((name, content) in files) {
                out.putNextEntry(ZipEntry(name))
                out.write(content)
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Before fun nestedVolumes() {
        mountTestVolume(tmp.root)
        setAccess(true)
        // Both volumes reuse filenames, and the third and fourth pages share a spread.
        val a = zip("10.png" to png(2), "2.png" to png(1), "1.png" to png(0))
        val b = zip("11.png" to png(6), "10.png" to png(5), "2.png" to png(4), "1.png" to png(3))
        tmp.newFile("C.zip").writeBytes(zip("B.zip" to b, "A.zip" to a))
    }

    @Test fun documentRendersEachVolumeInNumericOrderAndReversesTheWholeBook() {
        for (order in listOf(ImageOrder.ASCENDING, ImageOrder.DESCENDING)) {
            Document(app, uri).use { document ->
                document.open(order = order)
                assertEquals("C.zip", document.name)
                assertEquals("zip", document.format)
                assertEquals(colors.size, document.count)
                assertEquals(colors.size, checkNotNull(document.media).count)
                val actual = colors.indices.map { page ->
                    val image = document.renderImage(page, 360, 640, 1, software = true) as BitmapDrawable
                    image.bitmap.getPixel(20, 30)
                }
                assertEquals(if (order == ImageOrder.ASCENDING) colors else colors.reversed(), actual)
            }
        }
    }

    private fun open() = Robolectric.buildActivity(ReaderActivity::class.java,
        Intent(app, ReaderActivity::class.java).setData(uri)).setup()

    private fun View.pageWidths(): List<Int> = when (this) {
        is ZoomView -> listOf((drawable as BitmapDrawable).bitmap.width)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).pageWidths() }
        else -> emptyList()
    }

    private fun ReaderActivity.awaitSpread(left: Int, right: Int) {
        val content = findViewById<View>(android.R.id.content)
        val main = shadowOf(Looper.getMainLooper())
        repeat(400) {
            main.idleFor(20, TimeUnit.MILLISECONDS)
            if (content.pageWidths() == listOf(left, right)) return
            Thread.sleep(10)
        }
        fail("Expected spread widths [$left, $right], found ${content.pageWidths()}")
    }

    @Test @Config(qualifiers = "w800dp-h480dp-land-mdpi")
    fun spreadCrossesTheVolumeBoundaryAndReopensOnTheSameSourcePageInReverse() {
        app.settings.edit().putBoolean(WIDE, true).putString(IMAGE_EFFECT, TurnEffect.NONE.name).apply()
        open().use { controller ->
            val reader = controller.get()
            reader.awaitSpread(40, 41)
            reader.tapReader(0.9f)
            reader.awaitSpread(42, 43) // A/10.png and B/1.png
        }
        val saved = Recent(uri, "C.zip", "zip", 2, colors.size, 0f)
        assertEquals(listOf(saved), History(app).list())
        app.settings.edit().putString(IMAGE_ORDER, ImageOrder.DESCENDING.name).apply()
        open().use { controller ->
            val reader = controller.get()
            reader.awaitSpread(42, 41) // Source page 2 now occupies display position 4.
            reader.tapReader(0.1f)
            reader.awaitSpread(44, 43)
        }
        assertEquals(listOf(saved.copy(index = 4)), History(app).list())
    }
}
