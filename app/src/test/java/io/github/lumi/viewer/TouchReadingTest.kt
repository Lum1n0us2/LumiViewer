package io.github.lumi.viewer

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import org.junit.Assert.*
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
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w800dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TouchReadingTest {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val recent get() = History(app).list().first()

    @Before fun setUp() {
        mountTestVolume(files.root)
        setAccess(true)
        app.settings.edit()
            .putBoolean("paged", true).putBoolean("textWide", true)
            .putString("textEffect", "PAPER").putString("imageEffect", "PAPER")
            .putBoolean("wide", true).apply()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private fun open(name: String) =
        Robolectric.buildActivity(ReaderActivity::class.java, Intent(app, ReaderActivity::class.java)
            .setData(Uri.parse("lumi://primary/$name"))).setup()

    private fun frames(count: Int) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
    }

    private fun await(message: String, ready: () -> Boolean) {
        repeat(400) {
            frames(1)
            if (ready()) return
            Thread.sleep(10)
        }
        fail(message)
    }

    private fun View.nodes(): Sequence<View> = sequence {
        yield(this@nodes)
        if (this@nodes is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
        }
    }

    private fun ReaderActivity.views() = findViewById<View>(android.R.id.content).nodes()
    private fun ReaderActivity.seek() = views().filterIsInstance<SeekBar>().single()
    private fun ReaderActivity.assertNumber(value: String, visible: Boolean) {
        val label = views().filterIsInstance<TextView>().single { it.text.toString() == value }
        assertEquals("Page counter $value", visible, label.isShown)
        assertEquals("Seek bar at $value", visible, seek().isShown)
        val status = views().filterIsInstance<ReaderStatusBar>().single()
        assertEquals(value.replace(" ", ""), status.nodes().filterIsInstance<TextView>().last().text.toString())
    }

    private fun ReaderActivity.textPages() = views().filterIsInstance<TextPageFrame>()
        .filter { it.isShown && it.width > 0 }.toList()

    private fun TextPageFrame.body() = nodes().filterIsInstance<TextView>()
        .joinToString("") { it.text.toString() }

    private fun ReaderActivity.spread(): PaperSurface {
        await("Expected a pair of text pages") { textPages().size == 2 }
        val (left, right) = textPages()
        val facing = left.parent as FacingPages
        assertSame(facing, right.parent)
        assertEquals(left.right, right.left)
        assertEquals(facing.width, left.width + right.width)
        return facing.parent as PaperSurface
    }

    private fun PaperSurface.render(bitmap: Bitmap) {
        bitmap.eraseColor(context.getColor(R.color.paper))
        draw(Canvas(bitmap))
    }

    private fun PaperSurface.touch(down: Long, action: Int, fraction: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, fraction * width, height / 2f, 0)
        dispatchTouchEvent(event)
        event.recycle()
        frames(1)
    }

    private fun PaperSurface.tap(fraction: Float) {
        val down = SystemClock.uptimeMillis()
        touch(down, MotionEvent.ACTION_DOWN, fraction)
        touch(down, MotionEvent.ACTION_UP, fraction)
        frames(ViewConfiguration.getDoubleTapTimeout() / 16 + 2)
    }

    private enum class Release { TURN, RETURN, CANCEL }

    private fun PaperSurface.drag(
        forward: Boolean,
        release: Release = Release.TURN,
        duringMove: () -> Unit = {}
    ) {
        val current = getChildAt(0)
        val saved = recent
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, progress: Float) {
            val x = if (forward) 0.90f - progress else 0.10f + progress
            touch(down, action, x)
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        send(MotionEvent.ACTION_MOVE, 0.15f)
        send(MotionEvent.ACTION_MOVE, 0.7f)
        duringMove()
        assertEquals(saved, recent)
        assertEquals(1, childCount)
        assertSame(current, getChildAt(0))
        when (release) {
            Release.TURN -> send(MotionEvent.ACTION_UP, 0.7f)
            Release.RETURN -> {
                send(MotionEvent.ACTION_MOVE, 0.15f)
                send(MotionEvent.ACTION_MOVE, 0f)
                send(MotionEvent.ACTION_UP, 0f)
            }
            Release.CANCEL -> send(MotionEvent.ACTION_CANCEL, 0.7f)
        }
        frames(14)
        if (release == Release.TURN) {
            await("Turn did not reach its destination") { current !== getChildAt(0) && getChildAt(0).width > 0 }
        } else {
            assertSame(current, getChildAt(0))
            assertEquals(saved, recent)
        }
    }

    @Test fun crossingAnEpubChapterInBothDirectionsKeepsItsLastParagraph() {
        val uri = Uri.parse("lumi://primary/story.epub")
        epub(files.newFile("story.epub"), (1..70).joinToString("") { "<p>첫 장의 문단 $it</p>" })
        History(app).remember(Recent(uri, "story.epub", "epub", 1, 2, 0f))
        open("story.epub").use { c ->
            val reader = c.get()
            await("Second chapter") { reader.textPages().singleOrNull()?.body() == "두 번째 장" }
            val surface = reader.views().filterIsInstance<PaperSurface>().single()
            surface.drag(false, Release.CANCEL)
            frames(12)
            assertEquals(1, recent.index)
            assertEquals("두 번째 장", reader.textPages().single().body())
            surface.drag(false)
            assertEquals(0, recent.index)
            assertTrue(reader.textPages().last().body().endsWith("첫 장의 문단 70"))
            surface.drag(true)
            assertEquals(1, recent.index)
            assertEquals("두 번째 장", reader.textPages().single().body())
        }
    }

    private fun lines(count: Int) = (1..count).joinToString("\n") { "Line ${it.toString().padStart(3, '0')}" }

    @Test fun tapShowsIntermediateFramesWhenTheWholeWindowIsDrawn() {
        files.newFile("motion.txt").writeText(lines(100))
        open("motion.txt").use { controller ->
            val reader = controller.get()
            val surface = reader.spread()
            val root = reader.findViewById<View>(android.R.id.content)
            fun capture() = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(reader.getColor(R.color.paper))
                root.draw(Canvas(this))
            }
            val before = capture()
            val down = SystemClock.uptimeMillis()
            surface.touch(down, MotionEvent.ACTION_DOWN, 0.9f)
            surface.touch(down, MotionEvent.ACTION_UP, 0.9f)
            frames(9)
            val lifting = capture()
            frames(7)
            val crossing = capture()
            frames(18)
            val after = capture()
            assertFalse(before.sameAs(lifting))
            assertFalse(lifting.sameAs(crossing))
            assertFalse(crossing.sameAs(after))
            assertEquals(2, reader.seek().progress)
        }
    }

    @Test fun textEdgeTapsTurnOneSpreadAndRestoreTheOriginalPosition() {
        files.newFile("notes.txt").writeText(lines(100))
        open("notes.txt").use { controller ->
            val reader = controller.get()
            val surface = reader.spread()
            fun text() = reader.textPages().joinToString("") { it.body() }
            val first = text()
            val saved = recent
            surface.tap(0.1f)
            assertEquals(saved, recent)
            surface.tap(0.9f)
            await("Right tap should turn to pages 3–4") { reader.seek().progress == 2 && reader.textPages().size == 2 }
            assertTrue(recent.scroll > 0f)
            assertTrue(lines(100).startsWith(first + text()))
            assertFalse(reader.seek().isShown)
            surface.tap(0.1f)
            await("Left tap should restore pages 1–2") { text() == first }
            assertEquals(0, reader.seek().progress)
            assertEquals(saved, recent)
        }
    }

    @Test fun textDragShowsPreviewButDoesNotSaveOrReplacePagesUntilReleased() {
        files.newFile("notes.txt").writeText(lines(100))
        open("notes.txt").use { controller ->
            val reader = controller.get()
            val surface = reader.spread()
            val first = reader.textPages()
            val original = first.joinToString("") { it.body() }
            assertFalse(reader.seek().isShown)
            reader.tapReaderCenter()
            val count = reader.views().filterIsInstance<TextView>()
                .first { it.isShown && it.text.startsWith("1–2 / ") }.text.toString().substringAfterLast(' ').toInt()
            assertTrue(count >= 4)
            reader.assertNumber("1–2 / $count", visible = true)
            reader.tapReaderCenter()
            assertTrue(original.startsWith("Line 001\n"))
            val rest = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
            val preview = Bitmap.createBitmap(rest.width, rest.height, rest.config!!)
            surface.render(rest)
            for (release in listOf(Release.RETURN, Release.CANCEL, Release.TURN)) {
                surface.drag(true, release) {
                    surface.render(preview)
                    assertFalse("A held drag must draw the paper preview", rest.sameAs(preview))
                    assertEquals(first, reader.textPages())
                    reader.assertNumber("1–2 / $count", visible = false)
                    assertEquals(0, reader.seek().progress)
                }
                if (release != Release.TURN) {
                    reader.assertNumber("1–2 / $count", visible = false)
                    surface.render(preview)
                    assertTrue("The preview must disappear on cancellation", rest.sameAs(preview))
                }
            }
            reader.tapReaderCenter()
            reader.assertNumber("3–4 / $count", visible = true)
            assertEquals(2, reader.seek().progress)
            assertTrue(recent.scroll > 0f)
            val second = reader.textPages().joinToString("") { it.body() }
            assertTrue(lines(100).startsWith(original + second))
            assertTrue(second.isNotEmpty())
            reader.tapReaderCenter()
            surface.drag(false) {
                reader.assertNumber("3–4 / $count", visible = false)
                assertEquals(2, reader.seek().progress)
            }
            reader.tapReaderCenter()
            reader.assertNumber("1–2 / $count", visible = true)
            assertEquals(original, reader.textPages().joinToString("") { it.body() })
            assertEquals(0f, recent.scroll)
        }
    }

    @Test fun oddFinalTextPageStaysVisibleAfterRotatingToPortrait() {
        // Measure the device's actual line capacity instead of assuming a specific system font.
        files.newFile("measure.txt").writeText(lines(100))
        val rows = open("measure.txt").use { controller ->
            val reader = controller.get()
            reader.spread()
            reader.textPages().first().body().count { it == '\n' }
        }
        assertTrue(rows > 3)
        val text = lines(rows * 4 + rows / 2)
        files.newFile("odd.txt").writeText(text)
        open("odd.txt").use { controller ->
            val reader = controller.get()
            val surface = reader.spread()
            reader.assertNumber("1–2 / 5", visible = false)
            surface.drag(true)
            reader.assertNumber("3–4 / 5", visible = false)
            surface.drag(true)
            reader.tapReaderCenter()
            reader.assertNumber("5 / 5", visible = true)
            assertTrue(reader.textPages().single().body().endsWith(text.substringAfterLast('\n')))
            assertFalse(reader.views().first { it.contentDescription == "다음 페이지" }.isEnabled)
            assertEquals(1f, recent.scroll)
            // Robolectric must be able to dispatch the new window's first traversal on recreate.
            ShadowChoreographer.setPaused(false)
            RuntimeEnvironment.setQualifiers("w480dp-h800dp-port-mdpi")
            controller.recreate()
            val portrait = controller.get()
            await("Last text page was not restored") { portrait.textPages().size == 1 }
            assertEquals(480, portrait.resources.configuration.screenWidthDp)
            assertFalse(portrait.textPages().single().parent is FacingPages)
            assertTrue(portrait.seek().isShown)
            assertEquals(portrait.seek().max, portrait.seek().progress)
            assertTrue(portrait.textPages().single().body().endsWith(text.substringAfterLast('\n')))
        }
    }

    private fun withComic(test: (ReaderActivity, PaperSurface) -> Unit) {
        val page = Bitmap.createBitmap(400, 320, Bitmap.Config.ARGB_8888)
        ZipOutputStream(files.newFile("comic.zip").outputStream()).use { zip ->
            listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW).forEachIndexed { i, color ->
                zip.putNextEntry(ZipEntry("$i.png"))
                page.eraseColor(color)
                page.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }
        open("comic.zip").use { controller ->
            val reader = controller.get()
            await("ZIP spread did not load") {
                reader.views().filterIsInstance<ZoomView>().count { it.width > 0 } == 2
            }
            val pair = reader.views().filterIsInstance<FacingPages>().single()
            test(reader, pair.parent as PaperSurface)
        }
    }

    @Test fun zipTapsUseTheOuterEdgesOfTheWholeSpreadAndRespectBothEnds() {
        withComic { reader, surface ->
            val first = recent
            surface.tap(0.1f)
            reader.assertNumber("1–2 / 4", visible = false)
            assertEquals(first, recent)
            surface.tap(0.9f)
            await("Right tap should open the last ZIP spread") { recent.index == 2 }
            reader.assertNumber("3–4 / 4", visible = false)
            val last = recent
            surface.tap(0.9f)
            reader.assertNumber("3–4 / 4", visible = false)
            assertEquals(last, recent)
            // This is the left edge of the right page, but near the middle of the spread.
            surface.tap(0.55f)
            reader.assertNumber("3–4 / 4", visible = true)
            assertEquals(last, recent)
            surface.tap(0.45f)
            reader.assertNumber("3–4 / 4", visible = false)
            surface.tap(0.1f)
            await("Left tap should restore the first ZIP spread") { recent.index == 0 }
            reader.assertNumber("1–2 / 4", visible = false)
            assertEquals(first, recent)
        }
    }

    @Test fun zipPreviewShowsTheDestinationBeforeCommittingTheSpread() {
        withComic { reader, surface ->
            val pixels = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
            fun rightPageColor(): Int {
                surface.render(pixels)
                return pixels.getPixel(pixels.width * 4 / 5, pixels.height / 2)
            }
            assertEquals(Color.GREEN, rightPageColor())
            surface.drag(true) {
                await("ZIP preview did not reveal page four while held") { rightPageColor() == Color.YELLOW }
                // The finger is at 20% of the width. Page two still crosses
                // page one, followed by both halves of the destination.
                fun colorAt(percent: Int) = pixels.getPixel(pixels.width * percent / 100, pixels.height / 2)
                assertEquals(Color.RED, colorAt(5))
                assertEquals(Color.GREEN, colorAt(16))
                assertEquals(Color.BLUE, colorAt(35))
                reader.assertNumber("1–2 / 4", visible = false)
                assertEquals(0, recent.index)
            }
            assertEquals(2, recent.index)
            reader.tapReaderCenter()
            reader.assertNumber("3–4 / 4", visible = true)
            assertEquals(Color.YELLOW, rightPageColor())
        }
    }
}
