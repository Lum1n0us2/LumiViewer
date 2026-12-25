package io.github.lumi.viewer

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
        val a = zip("1권/10.png" to png(2), "1권/2.png" to png(1), "1권/1.png" to png(0))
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

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup)
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
    }

    private fun ReaderActivity.views() = findViewById<View>(android.R.id.content).descendants()
    private fun ReaderActivity.images() = views().filterIsInstance<ZoomView>()
    private fun ReaderActivity.settingsControl() = views().single { it.contentDescription == getString(R.string.settings) }

    private fun ReaderActivity.awaitPages(vararg widths: Int) {
        fun actual() = images().map { (it.drawable as BitmapDrawable).bitmap.width }.toList()
        val expected = widths.toList()
        val main = shadowOf(Looper.getMainLooper())
        repeat(400) {
            main.idleFor(20, TimeUnit.MILLISECONDS)
            if (actual() == expected) return
            Thread.sleep(10)
        }
        fail("Expected page widths $expected, found ${actual()}")
    }

    private fun ReaderActivity.assertNames(title: String, vararg pageLabels: String) {
        fun View.visibleTitle() = descendants().filterIsInstance<TextView>().single { it.isShown }.text.toString()
        assertEquals(title, views().filterIsInstance<ReaderStatusBar>().single().visibleTitle())
        assertEquals(title, (settingsControl().parent as View).visibleTitle())
        assertEquals(pageLabels.toList(), images().map { it.contentDescription.toString() }.toList())
    }

    @Test fun returningFromSettingsUpdatesTheCurrentPageWithoutReloadingIt() {
        app.settings.edit().putString(STATUS_BAR, StatusMode.FILE.name).putString(IMAGE_EFFECT, TurnEffect.NONE.name).apply()
        open().use { controller ->
            val reader = controller.get()
            fun select(value: String) {
                val page = reader.images().single()
                assertTrue(reader.settingsControl().performClick())
                controller.pause()
                val intent = shadowOf(reader).nextStartedActivity
                Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use {
                    it.get().selectOption("내부 파일명 표시", value)
                }
                controller.resume()
                assertSame(page, controller.get().images().single())
            }
            reader.awaitPages(40)
            reader.tapReaderCenter()
            reader.assertNames("C.zip", "C.zip, 1페이지")
            select("ON")
            reader.assertNames("1.png", "1.png, 1페이지")
            reader.tapReader(0.9f)
            reader.awaitPages(41)
            reader.assertNames("2.png", "2.png, 2페이지")
            select("OFF")
            reader.assertNames("C.zip", "C.zip, 2페이지")
        }
        val last = History(app).list().single()
        assertTrue(last.zipId!!.contains('/'))
        assertEquals(Recent(uri, "C.zip", "zip", 1, colors.size, 0f), last.copy(zipId = null))
    }

    @Test @Config(qualifiers = "w800dp-h480dp-land-mdpi")
    fun spreadCrossesTheVolumeBoundaryAndReopensOnTheSameSourcePageInReverse() {
        app.settings.edit().putBoolean(WIDE, true).putString(IMAGE_EFFECT, TurnEffect.NONE.name)
            .putString(STATUS_BAR, StatusMode.FILE.name).putBoolean(SHOW_INNER_NAME, true).apply()
        open().use { controller ->
            val reader = controller.get()
            reader.awaitPages(40, 41)
            reader.tapReaderCenter()
            reader.assertNames("1.png · 2.png", "1.png, 1페이지", "2.png, 2페이지")
            reader.tapReader(0.9f)
            reader.awaitPages(42, 43)
            reader.assertNames("10.png · 1.png", "10.png, 3페이지", "1.png, 4페이지")
        }
        val saved = Recent(uri, "C.zip", "zip", 2, colors.size, 0f)
        val firstId = History(app).list().single().zipId!!
        assertEquals(listOf(saved.copy(zipId = firstId)), History(app).list())
        app.settings.edit().putString(IMAGE_ORDER, ImageOrder.DESCENDING.name).apply()
        open().use { controller ->
            val reader = controller.get()
            reader.awaitPages(42, 41) // Source page 2 now occupies display position 4.
            reader.tapReaderCenter()
            reader.assertNames("10.png · 2.png", "10.png, 5페이지", "2.png, 6페이지")
            reader.tapReader(0.1f)
            reader.awaitPages(44, 43)
            reader.assertNames("2.png · 1.png", "2.png, 3페이지", "1.png, 4페이지")
        }
        val nextId = History(app).list().single().zipId!!
        assertTrue(firstId.substringBefore('/') != nextId.substringBefore('/'))
        assertEquals(listOf(saved.copy(index = 4, zipId = nextId)), History(app).list())
    }

    @Test fun changingEncodingResortsAndKeepsTheActualImageAcrossReopens() {
        // In Korean order 첫 follows 가. Reading C3 B9 as UTF-8 moves it to the front.
        ZipOutputStream(tmp.root.resolve("C.zip").outputStream(), charset("MS949")).use { out ->
            for ((i, name) in listOf("첫.png", "가.png").withIndex()) {
                out.putNextEntry(ZipEntry(name))
                out.write(png(i))
                out.closeEntry()
            }
        }
        app.settings.edit().putString(STATUS_BAR, StatusMode.FILE.name).putBoolean(SHOW_INNER_NAME, true)
            .putString(IMAGE_EFFECT, TurnEffect.NONE.name).apply()
        open().use { controller ->
            controller.get().apply {
                awaitPages(41)
                tapReader(0.9f)
                awaitPages(40)
                tapReaderCenter()
                assertNames("첫.png", "첫.png, 2페이지")
            }
            controller.pause()
            Robolectric.buildActivity(SettingsActivity::class.java).setup().use {
                it.get().selectOption("압축파일명 인코딩", "UTF-8")
            }
            controller.resume()
            shadowOf(Looper.getMainLooper()).idle()
            controller.get().awaitPages(40)
            controller.get().assertNames("ù.png", "ù.png, 1페이지")
        }
        assertEquals(0, History(app).list().single().index)
        app.settings.edit().putString(ZIP_ENCODING, ZipEncoding.CP949.name).apply()
        open().use { controller ->
            controller.get().apply {
                awaitPages(40)
                tapReaderCenter()
                assertNames("첫.png", "첫.png, 2페이지")
            }
        }
    }
}
