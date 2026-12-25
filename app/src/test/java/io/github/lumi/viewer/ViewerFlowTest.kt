package io.github.lumi.viewer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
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
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val history get() = History(app).list().firstOrNull()

    @Before fun setUp() {
        mountTestVolume(tmp.root)
        setAccess(true)
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup)
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
    }

    private fun Activity.views() = findViewById<View>(android.R.id.content).descendants()
    private fun Activity.button(name: String) = views().first { it.contentDescription == name }
        .also { assertTrue("Expected a visible control: $name", it.isShown) }
    private fun Activity.label(name: String) = views().filterIsInstance<TextView>().first { it.text.toString() == name }
    private fun Activity.images() = views().filterIsInstance<ZoomView>().count()
    private fun Activity.seekBar() = views().filterIsInstance<SeekBar>().single()
    private fun ReaderActivity.readerStatus() = views().filterIsInstance<ReaderStatusBar>().single()
    private fun ReaderActivity.statusLabels() = readerStatus().descendants().filterIsInstance<TextView>()
        .filter { it.isShown }.map { it.text.toString() }.toList()
    private fun open(file: String, folder: String? = null) =
        Robolectric.buildActivity(ReaderActivity::class.java, Intent(app, ReaderActivity::class.java).apply {
            data = Uri.parse("lumi://primary/$file")
            if (folder != null) putExtra(IMAGE_FOLDER, "lumi://primary/$folder")
        }).setup()

    private fun await(ready: () -> Boolean) {
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (ready()) return
            Thread.sleep(10)
        }
        fail("Reader did not reach the requested page")
    }

    private fun ReaderActivity.assertReaderLayout(controls: Boolean, navigation: Boolean) {
        val content = findViewById<View>(android.R.id.content)
        val surface = views().filterIsInstance<PaperSurface>().single()
        assertEquals(content.width, surface.width)
        val status = readerStatus()
        assertTrue(status.height > 0)
        assertEquals(content.width, status.width)
        assertEquals(content.height, status.height + surface.height)
        fun View.windowY() = IntArray(2).also { getLocationInWindow(it) }[1]
        assertEquals(content.windowY(), status.windowY())
        assertEquals(status.windowY() + status.height, surface.windowY())
        assertEquals(controls, views().single { it.contentDescription == getString(R.string.settings) }.isShown)
        assertEquals(navigation, seekBar().isShown)
    }

    @Test fun readerStatusTracksTheImageAndPageAndCanReleaseItsSpace() {
        val folder = tmp.newFolder("Status")
        val image = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        for (n in 1..2) {
            folder.resolve("$n.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        open("Status/1.png", "Status").use { c ->
            fun ready() = c.get().views().any { it is ZoomView && it.isLaidOut }
            await { ready() }
            c.get().assertReaderLayout(false, false)
            val initial = c.get().statusLabels()
            assertTrue("1.png" in initial)
            assertTrue("1/2" in initial)
            assertEquals(3, initial.size)
            fun changeStatus(choice: String) {
                c.get().button("설정").performClick()
                c.pause()
                val intent = shadowOf(c.get()).nextStartedActivity
                Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use {
                    it.get().selectOption("상태바", choice)
                }
                c.resume()
            }
            c.get().tapReaderCenter()
            changeStatus("파일명 + 페이지 + 진행률")
            await { ready() && c.get().statusLabels().any { it.endsWith("50%") } }
            c.get().tapReaderCenter()
            c.get().assertReaderLayout(false, false)
            assertEquals(listOf("1.png", "1/2  50%"), c.get().statusLabels())
            c.get().tapReader(0.9f)
            await { history?.name == "2.png" && ready() }
            assertEquals(listOf("2.png", "2/2  100%"), c.get().statusLabels())
            c.get().tapReaderCenter()
            changeStatus("표시하지 않음")
            await { ready() && c.get().views().none { it is ReaderStatusBar } }
            assertEquals(1, c.get().seekBar().progress)
            val surface = c.get().views().filterIsInstance<PaperSurface>().single()
            val content = c.get().findViewById<View>(android.R.id.content)
            assertEquals(content.width, surface.width)
            assertEquals(content.height, surface.height)
        }
    }

    @Test fun changingTapDirectionAppliesOnReturnWithoutReopeningTheBook() {
        app.settings.edit().putBoolean(PAGED, true).putString(TEXT_EFFECT, TurnEffect.NONE.name).apply()
        tmp.newFile("tap.txt").writeText("다음 쪽으로 넘기기\n".repeat(150))
        open("tap.txt").use { controller ->
            val reader = controller.get()
            fun page() = reader.views().filterIsInstance<TextPageFrame>().singleOrNull()
            await { page()?.isLaidOut == true }
            reader.tapReader(0.9f)
            assertEquals(1, reader.seekBar().progress)
            val current = checkNotNull(page())
            controller.pause()
            Robolectric.buildActivity(SettingsActivity::class.java).setup().use {
                it.get().selectOption("탭 방향 설정", "왼쪽 다음 · 오른쪽 이전")
            }
            controller.resume()
            assertSame(current, page())
            reader.tapReader(0.1f)
            assertEquals(2, reader.seekBar().progress)
            reader.tapReader(0.9f)
            assertEquals(1, reader.seekBar().progress)
            reader.tapReaderCenter()
            reader.button("다음 페이지").performClick()
            assertEquals(2, reader.seekBar().progress)
        }
    }

    @Test fun volumeKeysTurnOncePerPressInPagedAndScrollingText() {
        app.settings.edit().putString(PAGE_INPUT, PageInput.VOLUME.name)
            .putBoolean(REVERSE_TAPS, true)
            .putString(TEXT_EFFECT, TurnEffect.NONE.name).putBoolean(PAGED, true).apply()
        tmp.newFile("volume.txt").writeText("음량 키로 읽기\n".repeat(150))
        open("volume.txt").use { controller ->
            val reader = controller.get()
            await { reader.views().any { it is TextPageFrame && it.isLaidOut } }
            reader.tapReader(0.9f)
            assertEquals(0, reader.seekBar().progress)
            val pageCount = reader.seekBar().max + 1
            assertTrue("1/$pageCount" in reader.statusLabels())
            fun key(code: Int, action: Int = KeyEvent.ACTION_DOWN, repeats: Int = 0) {
                assertTrue(reader.dispatchKeyEvent(KeyEvent(0, 0, action, code, repeats)))
            }
            key(KeyEvent.KEYCODE_VOLUME_DOWN)
            key(KeyEvent.KEYCODE_VOLUME_DOWN, repeats = 1)
            key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP)
            assertEquals(1, reader.seekBar().progress)
            assertTrue("2/$pageCount" in reader.statusLabels())
            key(KeyEvent.KEYCODE_VOLUME_UP)
            assertEquals(0, reader.seekBar().progress)
            assertTrue("1/$pageCount" in reader.statusLabels())
        }
        app.settings.edit().putBoolean(PAGED, false).apply()
        open("volume.txt").use { controller ->
            val reader = controller.get()
            fun scroll() = reader.views().filterIsInstance<ScrollView>().singleOrNull()
            await { scroll()?.isLaidOut == true }
            assertTrue(reader.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
            shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS)
            val view = checkNotNull(scroll())
            view.computeScroll()
            assertTrue(view.scrollY in view.height / 2 until view.height)
        }
    }

    @Test fun randomOrderKeepsItsPlaceAcrossRecreationWithoutChangingAnyHistory() {
        app.settings.edit().putString(IMAGE_ORDER, ImageOrder.RANDOM.name)
            .putString(IMAGE_EFFECT, TurnEffect.NONE.name).apply()
        val folder = tmp.newFolder("Random")
        val page = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        for (number in 1..5) {
            folder.resolve("$number.png").outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val record = Recent(Uri.parse("lumi://primary/Random/3.png"), "3.png", "png", 0, 1, 0f)
        History(app).remember(record)
        open("Random/3.png", "Random").use { c ->
            fun toolbarName() = (c.get().button("설정").parent as View).descendants().filterIsInstance<TextView>()
                .single { it.isShown && it.text.endsWith(".png") }.text.toString()
            await { c.get().images() == 1 }
            c.get().tapReaderCenter()
            assertEquals("3.png", toolbarName())
            c.get().button("다음 페이지").performClick()
            await { c.get().images() == 1 && c.get().seekBar().progress == 1 }
            val fileName = toolbarName()
            assertNotEquals(record.name, fileName)
            c.recreate()
            await { c.get().images() == 1 && c.get().seekBar().progress == 1 }
            assertEquals(fileName, toolbarName())
            assertEquals(listOf(record), History(app).list())
        }
        assertEquals(listOf(record), History(app).list())
        tmp.newFile("normal.txt").writeText("텍스트는 기록을 유지합니다.")
        open("normal.txt").use { await { history?.name == "normal.txt" } }
        assertEquals(record, History(app).list().last())
    }

    @Test fun randomZipIgnoresSavedPageAndLeavesRecentPositionAndOrderIntact() {
        val page = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        ZipOutputStream(tmp.newFile("archive.zip").outputStream()).use { zip ->
            for (n in 1..3) {
                zip.putNextEntry(ZipEntry("$n.png"))
                page.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }
        val last = Recent(Uri.parse("lumi://primary/archive.zip"), "archive.zip", "zip", 2, 3, 0f)
        val book = Recent(Uri.parse("lumi://primary/book.txt"), "book.txt", "txt", 0, 1, 0f)
        History(app).apply { remember(last); remember(book) }
        app.settings.edit().putString(IMAGE_ORDER, ImageOrder.RANDOM.name)
            .putString(PAGE_INPUT, PageInput.VOLUME.name).apply()
        open("archive.zip").use { c ->
            await { c.get().images() == 1 }
            assertEquals(0, c.get().seekBar().progress)
            c.get().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN))
            await { c.get().images() == 1 && c.get().seekBar().progress == 1 }
            assertEquals(listOf(book, last), History(app).list())
        }
        assertEquals(listOf(book, last), History(app).list())
        app.settings.edit().putString(IMAGE_ORDER, ImageOrder.ASCENDING.name).apply()
        open("archive.zip").use { c ->
            await { c.get().images() == 1 }
            assertEquals(2, c.get().seekBar().progress)
        }
    }

    @Test fun edgeTapsScrollOneScreenAndReturnToThePreviousChapterBottom() {
        epub(tmp.newFile("scroll.epub"), "<p>한 화면씩 이동</p>".repeat(60))
        open("scroll.epub").use { c ->
            val reader = c.get()
            fun current() = reader.views().filterIsInstance<ScrollView>().singleOrNull()
            await { current()?.isLaidOut == true }
            val view = checkNotNull(current())
            fun tap(x: Float) {
                reader.tapReader(x)
                shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS)
                current()?.computeScroll()
            }
            tap(0.9f)
            assertTrue(view.scrollY in view.height / 2 until view.height)
            assertEquals(0, history?.index)
            tap(0.1f)
            assertEquals(0, view.scrollY)
            val bottom = view.getChildAt(0).height - view.height
            view.scrollTo(0, bottom)
            val lastPage = reader.statusLabels().last()
            assertTrue(lastPage.startsWith("1/2장 "))
            tap(0.9f)
            await { history?.index == 1 && current()?.isLaidOut == true }
            assertEquals(0, current()?.scrollY)
            assertTrue("2/2장 1/1쪽" in reader.statusLabels())
            tap(0.1f)
            await { history?.index == 0 && current()?.isLaidOut == true }
            assertEquals(bottom, current()?.scrollY)
            assertEquals(lastPage, reader.statusLabels().last())
            reader.assertReaderLayout(false, false)
        }
    }

    @Test fun fullscreenScrollKeepsPositionAndEachNewOpeningStartsWithoutControls() {
        tmp.newFile("scroll.txt").writeText("스크롤 위치 확인\n".repeat(100))
        repeat(2) {
            open("scroll.txt").use { c ->
                val reader = c.get()
                fun scroll() = reader.views().filterIsInstance<ScrollView>().singleOrNull()
                await { scroll()?.isLaidOut == true }
                reader.assertReaderLayout(false, false)
                val view = checkNotNull(scroll())
                view.scrollTo(0, 220)
                reader.tapReaderCenter()
                reader.assertReaderLayout(true, false)
                assertEquals(220, view.scrollY)
                assertSame(view, scroll())
                // Close with the toolbar showing. A fresh reader starts in full screen.
            }
        }
    }

    @Test @Config(qualifiers = "w800dp-h480dp-land-mdpi")
    fun epubCenterTapOverlaysBothToolbarsWithoutRepaginatingOrTurning() {
        app.settings.edit().putBoolean("paged", true).apply()
        epub(tmp.newFile("pages.epub"), (1..100).joinToString("") { "<p>문단 $it</p>" })
        open("pages.epub").use { c ->
            val reader = c.get()
            fun leaves() = reader.views().filterIsInstance<TextPageFrame>().filter { it.isLaidOut }.toList()
            await { leaves().size == 2 }
            val original = leaves()
            val height = original.first().height
            val saved = checkNotNull(history)
            reader.assertReaderLayout(false, false)
            for (visible in listOf(true, false)) {
                reader.tapReaderCenter()
                reader.assertReaderLayout(visible, visible)
                assertEquals(original, leaves())
                assertEquals(height, leaves().first().height)
                assertEquals(saved, history)
            }
        }
    }

    @Test fun singleImageKeepsZoomWhenTogglingToolsAndHasNoPageBar() {
        tmp.newFile("image.png").outputStream().use {
            Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        open("image.png").use { c ->
            val reader = c.get()
            fun image() = reader.views().filterIsInstance<ZoomView>().singleOrNull()
            await { image()?.isLaidOut == true }
            reader.assertReaderLayout(false, false)
            val page = checkNotNull(image())
            assertTrue(page.performAccessibilityAction(android.R.id.button1, null))
            assertFalse(page.canTurnPage)
            val zoomed = Matrix(page.imageMatrix)
            for (visible in listOf(true, false)) {
                reader.tapReaderCenter()
                reader.assertReaderLayout(visible, false)
                assertSame(page, image())
                assertEquals(zoomed, page.imageMatrix)
            }
        }
    }

    @Test fun homeOpensSettingsAndBothViewersKeepTheSharedPreferences() {
        val intent = Robolectric.buildActivity(MainActivity::class.java).setup().use {
            it.get().button("설정").performClick()
            shadowOf(it.get()).nextStartedActivity
        }
        assertEquals(SettingsActivity::class.java.name, intent.component?.className)
        Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use { controller ->
            val screen = controller.get()
            screen.assertSettingVisible("공통")
            assertEquals("세로 스크롤", screen.settingValue("읽기 방식"))
            screen.selectOption("읽기 방식", "페이지 넘김")
            val font = screen.openSetting("글자 크기")
            val larger = checkNotNull(font.window).decorView.descendants()
                .single { it.contentDescription == "글자 키우기" }
            assertTrue(larger.performClick())
            assertTrue(font.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(font.isShowing)
            assertEquals("슬라이드", screen.settingValue("애니메이션"))
            screen.selectOption("애니메이션", "페이드")
            screen.selectOption("가로 화면", "한 쪽씩 보기")
            controller.recreate()
            val restored = controller.get()
            assertEquals("페이드", restored.settingValue("애니메이션"))
            assertEquals("한 쪽씩 보기", restored.settingValue("가로 화면"))
            assertEquals("페이지 넘김", restored.settingValue("읽기 방식"))
            assertEquals("20 sp", restored.settingValue("글자 크기"))
            assertEquals(ViewerOptions(20, true, false, TurnEffect.FADE, TurnEffect.FADE, textWide = false),
                app.viewerOptions())
        }
    }

    @Test fun sharedPaperTurnsApplyToPagedTextAndRestoreTheFirstPage() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            val screen = controller.get()
            assertEquals("슬라이드", screen.settingValue("애니메이션"))
            screen.selectOption("읽기 방식", "페이지 넘김")
            screen.selectOption("애니메이션", "종이 넘김")
            controller.recreate()
            assertEquals("종이 넘김", controller.get().settingValue("애니메이션"))
        }
        assertEquals(TurnEffect.PAPER, app.viewerOptions().textEffect)
        assertEquals(TurnEffect.PAPER, app.viewerOptions().imageEffect)
        tmp.newFile("story.txt").writeText((1..100).joinToString("\n") { "기록 $it" })
        open("story.txt").use { c ->
            fun visibleText() = c.get().views().filterIsInstance<TextPageFrame>()
                .flatMap { it.descendants() }.filterIsInstance<TextView>()
                .firstOrNull { it.isShown && it.width > 0 }?.text?.toString()
            await { visibleText()?.startsWith("기록 1\n") == true }
            c.get().tapReaderCenter()
            val first = visibleText()
            c.get().button("다음 페이지").performClick()
            await { visibleText()?.let { it.isNotBlank() && it != first } == true }
            assertEquals(1, c.get().seekBar().progress)
            assertTrue(checkNotNull(history).scroll > 0f)
            c.get().button("이전 페이지").performClick()
            await { visibleText() == first }
            assertEquals(0f, checkNotNull(history).scroll)
        }
    }

    @Test fun choosingPaperFromTheImageReaderReplacesLegacyEffectsForBothViewers() {
        app.settings.edit().putString("textEffect", "FADE").putString("imageEffect", "NONE").apply()
        ZipOutputStream(tmp.newFile("pages.zip").outputStream()).use { zip ->
            for (width in listOf(40, 60)) {
                zip.putNextEntry(ZipEntry("$width.png"))
                Bitmap.createBitmap(width, 80, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if (width == 40) Color.BLUE else Color.RED)
                    compress(Bitmap.CompressFormat.PNG, 100, zip)
                }
                zip.closeEntry()
            }
        }
        open("pages.zip").use { c ->
            fun visibleWidth(): Int? {
                val page = c.get().views().filterIsInstance<ZoomView>().singleOrNull() ?: return null
                if (!page.isShown || page.width == 0) return null
                return (page.drawable as? BitmapDrawable)?.bitmap?.width
            }
            await { visibleWidth() == 40 }
            c.get().tapReaderCenter()
            c.get().button("설정").performClick()
            c.pause()
            val intent = shadowOf(c.get()).nextStartedActivity
            Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use { controller ->
                val screen = controller.get()
                screen.assertSettingVisible("그림 뷰어")
                assertEquals("뷰어별 설정", screen.settingValue("애니메이션"))
                screen.selectOption("애니메이션", "종이 넘김")
                controller.recreate()
                assertEquals("종이 넘김", controller.get().settingValue("애니메이션"))
            }
            c.resume()
            assertEquals(TurnEffect.PAPER, app.viewerOptions().textEffect)
            assertEquals(TurnEffect.PAPER, app.viewerOptions().imageEffect)
            await { visibleWidth() == 40 && c.get().button("다음 페이지").isEnabled }
            c.get().button("다음 페이지").performClick()
            await { visibleWidth() == 60 }
            assertEquals(1, history?.index)
            c.get().button("이전 페이지").performClick()
            await { visibleWidth() == 40 }
            assertEquals(0, history?.index)
        }
    }

    @Test fun textReflowsWhenReturningFromSettingsAndRestoresPage() {
        tmp.newFile("book.txt").writeText((1..200).joinToString("\n") { "$it 번째 줄" })
        open("book.txt").use { c ->
            await { c.get().views().filterIsInstance<ScrollView>().any { it.height > 0 } }
            c.get().tapReaderCenter()
            c.get().button("설정").performClick()
            c.pause()
            val intent = shadowOf(c.get()).nextStartedActivity
            Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use {
                it.get().assertSettingVisible("텍스트 뷰어")
                it.get().selectOption("읽기 방식", "페이지 넘김")
                it.get().selectOption("애니메이션", "없음")
            }
            c.resume()
            await { c.get().views().any { it is TextPageFrame } }
            assertTrue(c.get().seekBar().max > 1)
            c.get().button("다음 페이지").performClick()
            val progress = checkNotNull(history).scroll
            assertTrue(progress > 0f)
            assertEquals(1, c.get().seekBar().progress)
            c.recreate()
            await { c.get().seekBar().progress == 1 }
            assertEquals(progress, checkNotNull(history).scroll)
            c.get().button("이전 페이지").performClick()
            assertEquals(0f, checkNotNull(history).scroll)
        }
    }

    @Test fun pagingBackAcrossTextChunksOpensPreviousLastPage() {
        app.settings.edit().putBoolean("paged", true).apply()
        tmp.newFile("book.txt").writeText("abcdefghij\n".repeat(3000))
        History(app).remember(Recent(Uri.parse("lumi://primary/book.txt"), "book.txt", "txt", 1, 2, 0f))
        open("book.txt").use { c ->
            await { c.get().views().any { it is TextPageFrame } }
            c.get().tapReaderCenter()
            c.get().button("이전 페이지").performClick()
            await { history?.index == 0 && history?.scroll == 1f }
            c.get().button("다음 페이지").performClick()
            await { history?.index == 1 && history?.scroll == 0f }
        }
    }

    @Test @Config(qualifiers = "w800dp-h480dp-land-mdpi")
    fun folderImagesUseNaturalOrderAndRememberTheSelectedImage() {
        val folder = tmp.newFolder("Books")
        val page = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888)
        for (num in listOf(1, 10, 2)) {
            page.eraseColor(Color.rgb(10 * num, 40, 80))
            folder.resolve("$num.png").outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        folder.resolve("9.txt").writeText("skip")
        open("Books/2.png", "Books").use { c ->
            await { c.get().images() == 2 }
            assertTrue("1–2/3" in c.get().statusLabels())
            c.get().tapReaderCenter()
            assertEquals(1, c.get().seekBar().progress)
            await { c.get().label("1–2 / 3").width > 0 }
            assertEquals("1.png, 1페이지", c.get().views().filterIsInstance<ZoomView>().first().contentDescription)
            c.get().button("다음 페이지").performClick()
            await { c.get().images() == 1 }
            assertEquals("10.png", history?.name)
            assertEquals("lumi://primary/Books", history?.folder.toString())
            c.recreate()
            await { c.get().images() == 1 }
            assertEquals(2, c.get().seekBar().progress)
            assertFalse(c.get().button("다음 페이지").isEnabled)
            c.get().button("설정").performClick()
            val intent = shadowOf(c.get()).nextStartedActivity
            Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().use {
                it.get().assertSettingVisible("그림 뷰어")
            }
        }
        open("Books/1.png").use { c ->
            await { c.get().images() == 1 }
            c.get().tapReaderCenter()
            assertTrue(c.get().button("설정").isShown)
            assertFalse(c.get().seekBar().isShown)
        }
    }

    @Test @Config(qualifiers = "w800dp-h480dp-land-mdpi")
    fun damagedImageLeavesFacingPageReadableAndRetryRestoresPair() {
        val folder = tmp.newFolder("Pictures")
        val first = folder.resolve("1.png")
        val second = folder.resolve("2.png")
        val page = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888)
        first.outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        second.writeText("invalid image")
        open("Pictures/1.png", "Pictures").use { c ->
            await { c.get().images() == 1 }
            first.copyTo(second, overwrite = true)
            c.get().label("다시 시도").performClick()
            await { c.get().images() == 2 }
            RuntimeEnvironment.setQualifiers("w480dp-h800dp-port-mdpi")
            c.recreate()
            assertEquals(480, c.get().resources.configuration.screenWidthDp)
            await { c.get().images() == 1 }
            assertEquals("1.png", history?.name)
            if (!c.get().seekBar().isShown) c.get().tapReaderCenter()
            assertTrue(c.get().label("1 / 2").isShown)
        }
    }

    @Test @Config(qualifiers = "w800dp-h480dp-land-mdpi")
    fun oddZipSupportsBothSpreadsAndSinglePages() {
        val page = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        ZipOutputStream(tmp.newFile("comic.zip").outputStream()).use { zip ->
            for (n in 1..5) {
                zip.putNextEntry(ZipEntry("$n.png"))
                page.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }
        open("comic.zip").use { c ->
            await { c.get().images() == 2 }
            c.get().tapReaderCenter()
            c.get().button("다음 페이지").performClick()
            await { history?.index == 2 }
            assertTrue(c.get().label("3–4 / 5").isShown)
            c.get().button("다음 페이지").performClick()
            await { c.get().images() == 1 }
            assertEquals(4, history?.index)
            c.pause()
            app.settings.edit().putBoolean("wide", false).apply()
            c.resume()
            await { c.get().views().filterIsInstance<TextView>().any { it.text == "5 / 5" } && c.get().images() == 1 }
            c.get().button("이전 페이지").performClick()
            await { history?.index == 3 }
            assertEquals(1, c.get().images())
        }
    }
}
