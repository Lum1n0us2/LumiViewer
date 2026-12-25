package io.github.lumi.viewer

import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.SeekBar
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
import org.robolectric.shadows.ShadowAlertDialog
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderPromptTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val history get() = History(app).list()
    private val prompt get() = ShadowAlertDialog.getLatestAlertDialog()?.takeIf { it.isShowing }
    private var previousPage: ZoomView? = null
    // Identify the actual decoded page independently of its position in the reader.
    private val pages = linkedMapOf("10.png" to 60, "1.png" to 40, "20.png" to 70, "2.png" to 50)

    @Before fun setup() {
        mountTestVolume(tmp.root)
        setAccess(true)
        app.settings.edit().putString(IMAGE_ORDER, ImageOrder.ASK.name)
            .putString(IMAGE_EFFECT, TurnEffect.NONE.name).apply()
    }

    private fun png(width: Int): ByteArray {
        val image = Bitmap.createBitmap(width, 80, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLUE)
        val bytes = ByteArrayOutputStream()
        check(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        return bytes.toByteArray()
    }

    private fun comic(entries: Map<String, Int> = pages) {
        ZipOutputStream(tmp.newFile("comic.zip").outputStream()).use { zip ->
            for ((name, width) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(png(width))
                zip.closeEntry()
            }
        }
    }

    private fun open(file: String = "comic.zip", folder: String? = null) =
        Robolectric.buildActivity(ReaderActivity::class.java, Intent(app, ReaderActivity::class.java).apply {
            data = Uri.parse("lumi://primary/$file")
            if (folder != null) putExtra(IMAGE_FOLDER, "lumi://primary/$folder")
        }).setup()

    private fun View.views(): Sequence<View> = sequence {
        yield(this@views)
        if (this@views is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).views())
    }

    private fun await(message: String, ready: () -> Boolean) {
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (ready()) return
            Thread.sleep(10)
        }
        fail(message)
    }

    private fun awaitPrompt(): AlertDialog {
        await("Missing image order prompt") { prompt != null }
        return checkNotNull(prompt)
    }

    private fun AlertDialog.option(name: String) = checkNotNull(window).decorView.views()
        .single { it.contentDescription?.toString() == name }

    private fun AlertDialog.choose(name: String) {
        assertTrue(name, option(name).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(isShowing)
        assertEquals(ImageOrder.ASK, app.viewerOptions().imageOrder)
    }

    private fun ReaderActivity.awaitPage(position: Int): Int {
        val content = findViewById<View>(android.R.id.content)
        val slider = content.views().filterIsInstance<SeekBar>().single()
        fun page() = content.views().filterIsInstance<ZoomView>().singleOrNull()
        // The slider can advance before the decoder replaces the previous image.
        await("Page $position did not appear") {
            val current = page()
            prompt != null || (slider.progress == position && current !== previousPage && current?.isLaidOut == true)
        }
        assertNull("Unexpected image order prompt", prompt)
        val loaded = checkNotNull(page())
        previousPage = loaded
        return (loaded.drawable as BitmapDrawable).bitmap.width
    }

    @Test fun settingAsksOnEveryOpenAndKeepsTheSelectedFolderImageAcrossRecreation() {
        app.settings.edit().remove(IMAGE_ORDER).apply()
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            controller.get().selectOption("뷰어 내 정렬 방법", "선택 팝업 표시")
            assertEquals("선택 팝업 표시", controller.get().settingValue("뷰어 내 정렬 방법"))
            assertEquals(ImageOrder.ASK.name, app.settings.getString(IMAGE_ORDER, null))
        }
        val folder = tmp.newFolder("pages")
        // The modification order deliberately differs from the filename order.
        pages.entries.forEachIndexed { index, (name, width) ->
            val file = folder.resolve(name)
            file.writeBytes(png(width))
            assertTrue(file.setLastModified(1_700_000_000_000L + index * 60_000L))
        }
        open("pages/2.png", "pages").use { controller ->
            val dialog = awaitPrompt()
            assertTrue(history.isEmpty())
            for (name in listOf("파일명 오름차순", "파일명 내림차순", "수정일 오름차순", "수정일 내림차순",
                "파일 크기 오름차순", "파일 크기 내림차순", "확장자 오름차순", "확장자 내림차순", "무작위")) {
                val button = dialog.option(name)
                assertTrue(name, button.isShown && button.isEnabled && button.isClickable)
            }
            dialog.choose("파일명 내림차순")
            assertEquals(50, controller.get().awaitPage(2))
            controller.get().tapReader(0.9f)
            assertEquals(40, controller.get().awaitPage(3))
            assertEquals("1.png", history.first().name)
            controller.recreate()
            assertEquals(40, controller.get().awaitPage(3))
            controller.get().tapReader(0.1f)
            assertEquals(50, controller.get().awaitPage(2))
        }
        open("pages/2.png", "pages").use { controller ->
            awaitPrompt().choose("수정일 오름차순")
            assertEquals(50, controller.get().awaitPage(3))
            controller.get().tapReader(0.1f)
            assertEquals(70, controller.get().awaitPage(2))
        }
    }

    @Test fun ascendingZipRestoresSavedPageOnlyAfterChoosing() {
        comic()
        val saved = Recent(Uri.parse("lumi://primary/comic.zip"), "comic.zip", "zip", 2, pages.size, 0f)
        History(app).remember(saved)
        open().use { controller ->
            val dialog = awaitPrompt()
            assertEquals(listOf(saved), history)
            assertEquals(app.getString(R.string.order_resume, 3), dialog.option("파일명 오름차순").stateDescription)
            dialog.choose("파일명 오름차순")
            assertEquals(60, controller.get().awaitPage(2))
            controller.get().tapReader(0.9f)
            assertEquals(70, controller.get().awaitPage(3))
        }
        assertNotNull(history.single().zipId)
        assertEquals(saved.copy(index = 3), history.single().copy(zipId = null))
    }

    @Test fun descendingStartsAtTheEndEvenIfRotatedDuringTheFirstDecode() {
        comic()
        val saved = Recent(Uri.parse("lumi://primary/comic.zip"), "comic.zip", "zip", 1, pages.size, 0f)
        History(app).remember(saved)
        open().use { controller ->
            awaitPrompt().choose("파일명 내림차순")
            controller.recreate()
            assertEquals(70, controller.get().awaitPage(0))
            controller.get().tapReader(0.9f)
            assertEquals(60, controller.get().awaitPage(1))
            controller.recreate()
            assertEquals(60, controller.get().awaitPage(1))
        }
        assertEquals(saved.copy(index = 2, zipId = "0"), history.single())
    }

    @Test fun pdfDialogOffersOnlyPageDirectionsAndShuffleAndInheritsPrivacy() {
        tmp.newFile("cover.png").writeBytes(png(48))
        open("cover.png").use { controller ->
            val reader = controller.get()
            reader.awaitPage(0)
            reader.window.addFlags(FLAG_SECURE)
            var chosen: ImageOrder? = null
            val dialog = reader.readingOrderDialog("book.pdf", 16, pdf = true, resumePage = 7) { chosen = it }
            assertTrue(checkNotNull(dialog.window).attributes.flags and FLAG_SECURE != 0)
            assertEquals("7쪽부터", dialog.option("쪽 번호 오름차순").stateDescription)
            assertTrue(dialog.option("무작위").isClickable)
            assertFalse(checkNotNull(dialog.window).decorView.views().any {
                it.contentDescription?.toString() in setOf("파일명 오름차순", "수정일 오름차순", "파일 크기 오름차순", "확장자 오름차순")
            })
            dialog.choose("쪽 번호 내림차순")
            assertEquals(ImageOrder.DESCENDING, chosen)
        }
    }

    @Test fun onlyAnUnansweredPromptReturnsAfterBackgroundingOrRotation() {
        comic()
        open().use { controller ->
            val first = awaitPrompt()
            controller.pause().stop()
            assertFalse(first.isShowing)
            controller.restart().resume()
            val resumed = awaitPrompt()
            assertNotSame(first, resumed)
            RuntimeEnvironment.setQualifiers("w540dp-h360dp-land-mdpi")
            controller.recreate()
            assertEquals(Configuration.ORIENTATION_LANDSCAPE, controller.get().resources.configuration.orientation)
            assertFalse(resumed.isShowing)
            val rotated = awaitPrompt()
            assertTrue(history.isEmpty())
            rotated.choose("파일명 내림차순")
            assertEquals(70, controller.get().awaitPage(0))
            controller.pause().stop()
            controller.restart().resume()
            assertNull(prompt)
            controller.get().tapReader(0.9f)
            assertEquals(60, controller.get().awaitPage(1))
        }
    }

    @Test fun randomChoiceRetainsTheShuffleAndPositionWithoutWritingHistory() {
        comic()
        open().use { controller ->
            awaitPrompt().choose("무작위")
            val first = controller.get().awaitPage(0)
            controller.get().tapReader(0.9f)
            val second = controller.get().awaitPage(1)
            assertNotEquals(first, second)
            controller.recreate()
            assertEquals(second, controller.get().awaitPage(1))
            controller.get().tapReader(0.1f)
            assertEquals(first, controller.get().awaitPage(0))
        }
        assertTrue(history.isEmpty())
    }

    @Suppress("DEPRECATION")
    @Test fun cancelButtonAndBackBothCloseTheReaderWithoutRecording() {
        comic()
        for (back in listOf(false, true)) {
            open().use { controller ->
                val dialog = awaitPrompt()
                if (back) dialog.onBackPressed()
                else assertTrue(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
                await("Reader remained open after cancellation") { controller.get().isFinishing }
                assertFalse(dialog.isShowing)
            }
            assertTrue(history.isEmpty())
        }
    }

    @Test fun textAndSingleImagesDoNotNeedAnOrderChoice() {
        tmp.newFile("story.txt").writeText("본문")
        tmp.newFolder("solo").resolve("cover.png").writeBytes(png(48))
        comic(mapOf("only.png" to 64))
        open("story.txt").use {
            await("Text did not open") { prompt != null || history.firstOrNull()?.name == "story.txt" }
            assertNull(prompt)
        }
        open("solo/cover.png").use { assertEquals(48, it.get().awaitPage(0)) }
        open("solo/cover.png", "solo").use { assertEquals(48, it.get().awaitPage(0)) }
        open().use { assertEquals(64, it.get().awaitPage(0)) }
    }
}
