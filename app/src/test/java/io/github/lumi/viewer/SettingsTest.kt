package io.github.lumi.viewer

import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
class SettingsTest {
    private fun View.all(): Sequence<View> = sequence {
        yield(this@all)
        if (this@all is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).all())
    }

    private fun SettingsActivity.views() = findViewById<View>(android.R.id.content).all()
    private fun AlertDialog.views() = checkNotNull(window).decorView.all()
    private inline fun <reified T : View> AlertDialog.control() = views().filterIsInstance<T>().single()
    private fun AlertDialog.press(which: Int = AlertDialog.BUTTON_POSITIVE) {
        assertTrue(getButton(which).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(isShowing)
    }

    @Test fun oneScrollableListWithFourHeadingsAndReadOnlyVersion() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                assertSettingVisible("버전 정보")
                val titles = views().filterIsInstance<TextView>().filter { it.isAccessibilityHeading }
                    .map { it.text.toString() }.toList()
                assertEquals(listOf("설정", "공통", "뷰어 공통", "그림 뷰어", "텍스트 뷰어"), titles)
                assertFalse(views().any { it is Button || it is SeekBar || it is Switch || it is RadioButton })
                assertFalse(setting("버전 정보").isClickable)
                assertEquals("${BuildConfig.VERSION_NAME} (v${BuildConfig.VERSION_CODE})", settingValue("버전 정보"))
                val scroll = views().filterIsInstance<ScrollView>().single()
                val entries = scroll.all().filter { it.isClickable }.toList()
                assertEquals(16, entries.size)
                val texts = scroll.all().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                assertFalse("페이지 전환 효과" in texts)
                fun assertSection(title: String, section: String) {
                    assertEquals(1, texts.count { it == title })
                    assertEquals(section, texts.takeWhile { it != title }.last { it in titles })
                }
                for (title in listOf("앱 화면", "상태바", "가로 화면")) assertSection(title, "공통")
                assertSection("애니메이션", "뷰어 공통")
                assertSection("탭 방향 설정", "뷰어 공통")
                assertSection("내부 파일명 표시", "그림 뷰어")
                assertSection("압축파일명 인코딩", "그림 뷰어")
                assertSame(setting("압축파일명 인코딩"), entries[entries.indexOf(setting("내부 파일명 표시")) + 1])
                for (row in entries) {
                    assertTrue(row.height >= dp(48))
                    val labels = row.all().filterIsInstance<TextView>().toList()
                    assertEquals(3, labels.size)
                    assertTrue(labels.last().text.isNotBlank())
                    assertTrue(labels.last().textSize < labels.first().textSize)
                }
                assertTrue(views().filterIsInstance<TextView>().any { it.text == getString(R.string.input_description) })
                scroll.scrollTo(0, 270)
                assertEquals(270, scroll.scrollY)
            }
            controller.recreate()
            with(controller.get()) {
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(270, views().filterIsInstance<ScrollView>().single().scrollY)
            }
        }
    }

    @Test fun generalControlsAffectTheWindowAndRestoreSystemDefaults() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                assertEquals(ScreenMode.FULLSCREEN, viewerOptions().screenMode)
                assertEquals("전체화면", settingValue("앱 화면"))
                selectOption("앱 화면", "시스템 상태바 표시")
                val dialog = openSetting("화면 밝기")
                val slider = dialog.control<SeekBar>()
                assertFalse(slider.isEnabled)
                dialog.control<CheckBox>().performClick()
                assertTrue(slider.isEnabled)
                slider.progress = 34
                assertEquals(0.34f, dialog.window!!.attributes.screenBrightness, 0.001f)
                assertTrue(dialog.views().filterIsInstance<TextView>().any { it.text.toString() == "34%" })
                dialog.press()
                assertEquals(0.34f, window.attributes.screenBrightness, 0.001f)
                assertEquals("34%", settingValue("화면 밝기"))
                selectOption("화면 회전", "자동(센서)")
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, requestedOrientation)
            }
            controller.recreate()
            with(controller.get()) {
                assertEquals(0.34f, window.attributes.screenBrightness, 0.001f)
                assertEquals(ScreenMode.SYSTEM, viewerOptions().screenMode)
                assertEquals("시스템 상태바 표시", settingValue("앱 화면"))
                openSetting("화면 밝기").apply {
                    control<CheckBox>().performClick()
                    press()
                }
                assertEquals(LayoutParams.BRIGHTNESS_OVERRIDE_NONE, window.attributes.screenBrightness, 0f)
                selectOption("화면 회전", "세로")
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, requestedOrientation)
                selectOption("화면 회전", "가로")
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, requestedOrientation)
                selectOption("화면 회전", "시스템 연동")
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, requestedOrientation)
            }
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-night-mdpi")
    fun cancelAndBackDiscardStagedChangesAndOptionsOpenWithoutHelp() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                val prior = settings.all.toMap()
                openSetting("화면 밝기").apply {
                    control<CheckBox>().performClick()
                    control<SeekBar>().progress = 72
                    press(AlertDialog.BUTTON_NEGATIVE)
                }
                assertEquals(LayoutParams.BRIGHTNESS_OVERRIDE_NONE, window.attributes.screenBrightness, 0f)
                openSetting("글자 크기").apply {
                    views().first { it.contentDescription == "글자 키우기" }.performClick()
                    assertTrue(views().filterIsInstance<TextView>().any { it.text.toString() == "20 sp" })
                    cancel()
                }
                assertEquals("18 sp", settingValue("글자 크기"))
                openSetting("내용 감추기").apply {
                    control<Switch>().performClick()
                    press(AlertDialog.BUTTON_NEGATIVE)
                }
                val display = openSetting("앱 화면")
                assertEquals(listOf("시스템 상태바 표시", "전체화면", "전체화면 + 내비게이션 바 숨기기"),
                    (0 until display.listView.count).map { display.listView.getItemAtPosition(it).toString() })
                assertEquals(1, display.listView.checkedItemPosition)
                assertFalse(display.getButton(AlertDialog.BUTTON_NEUTRAL).isShown)
                assertFalse(display.views().filterIsInstance<TextView>().any { it.text.toString() == "도움말" })
                display.press(AlertDialog.BUTTON_NEGATIVE)
                assertEquals(prior, settings.all)
            }
        }
    }

    @Test fun legacyDisplayChoicesCarryOverAndNewModesSurviveRecreation() {
        val prefs = RuntimeEnvironment.getApplication().settings
        val choices = linkedMapOf(
            ScreenMode.SYSTEM to "시스템 상태바 표시",
            ScreenMode.FULLSCREEN to "전체화면",
            ScreenMode.IMMERSIVE to "전체화면 + 내비게이션 바 숨기기"
        )
        for (fullscreen in listOf(false, true)) {
            prefs.edit().remove(SCREEN_MODE).putBoolean(FULLSCREEN, fullscreen).apply()
            val legacy = if (fullscreen) ScreenMode.FULLSCREEN else ScreenMode.SYSTEM
            Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
                fun checkMode(mode: ScreenMode) {
                    val screen = controller.get()
                    assertEquals(mode, prefs.screenMode())
                    assertEquals(mode, screen.viewerOptions().screenMode)
                    assertEquals(choices.getValue(mode), screen.settingValue("앱 화면"))
                    screen.openSetting("앱 화면").apply {
                        assertEquals(choices.keys.indexOf(mode), listView.checkedItemPosition)
                        dismiss()
                    }
                }
                checkMode(legacy)
                controller.get().selectOption("앱 화면", choices.getValue(ScreenMode.IMMERSIVE))
                assertEquals(ScreenMode.IMMERSIVE.name, prefs.getString(SCREEN_MODE, null))
                controller.recreate()
                checkMode(ScreenMode.IMMERSIVE)
                controller.get().selectOption("앱 화면", choices.getValue(legacy))
                assertEquals(legacy.name, prefs.getString(SCREEN_MODE, null))
                checkMode(legacy)
            }
        }
    }

    @Test fun readerStatusOptionsPersistIndependentlyOfTheSystemBars() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            fun checkSelection(expected: String, mode: StatusMode) {
                val screen = controller.get()
                assertEquals(expected, screen.settingValue("상태바"))
                assertEquals(mode, screen.viewerOptions().statusMode)
                screen.openSetting("상태바").apply {
                    val choices = (0 until listView.count).map { listView.getItemAtPosition(it).toString() }
                    assertEquals(11, choices.size)
                    assertEquals(setOf("표시하지 않음", "현재 시각", "파일명", "페이지", "진행률",
                        "현재 시각 + 페이지", "현재 시각 + 진행률", "파일명 + 페이지", "파일명 + 진행률",
                        "파일명 + 페이지 + 진행률", "현재 시각 + 파일명 + 페이지"), choices.toSet())
                    assertEquals(expected, choices[listView.checkedItemPosition])
                    dismiss()
                }
            }
            checkSelection("현재 시각 + 파일명 + 페이지", StatusMode.CLOCK_FILE_PAGE)
            controller.get().selectOption("상태바", "파일명 + 페이지 + 진행률")
            controller.recreate()
            checkSelection("파일명 + 페이지 + 진행률", StatusMode.FILE_PAGE_PROGRESS)
            controller.get().selectOption("앱 화면", "시스템 상태바 표시")
            controller.get().selectOption("상태바", "표시하지 않음")
            controller.recreate()
            checkSelection("표시하지 않음", StatusMode.HIDDEN)
            assertEquals("시스템 상태바 표시", controller.get().settingValue("앱 화면"))
        }
    }

    @Test fun oldViewerDifferencesArePreservedUntilEachSharedChoiceIsMade() {
        val app = RuntimeEnvironment.getApplication()
        app.settings.edit().putBoolean(TEXT_WIDE, false).putBoolean(WIDE, true)
            .putString(TEXT_EFFECT, TurnEffect.FADE.name).putString(IMAGE_EFFECT, TurnEffect.NONE.name).apply()
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                for (title in listOf("가로 화면", "애니메이션")) {
                    assertEquals("뷰어별 설정", settingValue(title))
                    openSetting(title).apply {
                        assertEquals(-1, listView.checkedItemPosition)
                        dismiss()
                    }
                }
                assertEquals(TurnEffect.FADE, viewerOptions().textEffect)
                assertEquals(TurnEffect.NONE, viewerOptions().imageEffect)
                selectOption("애니메이션", "슬라이드")
                assertEquals("뷰어별 설정", settingValue("가로 화면"))
                assertFalse(viewerOptions().textWide)
                assertTrue(viewerOptions().wide)
                selectOption("가로 화면", "한 쪽씩 보기")
            }
            controller.recreate()
            with(controller.get()) {
                assertEquals("한 쪽씩 보기", settingValue("가로 화면"))
                assertFalse(viewerOptions().textWide)
                assertFalse(viewerOptions().wide)
                assertEquals("슬라이드", settingValue("애니메이션"))
                assertEquals(TurnEffect.SLIDE, viewerOptions().textEffect)
                assertEquals(TurnEffect.SLIDE, viewerOptions().imageEffect)
            }
        }
    }

    @Test fun tapDirectionFollowsTheInputModeWithoutLosingTheChoice() {
        val title = "탭 방향 설정"
        val normal = "왼쪽 이전 · 오른쪽 다음"
        val reversed = "왼쪽 다음 · 오른쪽 이전"
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            fun visibleRows() = controller.get().views().filter { it.isShown && it.isClickable }.toList()
            with(controller.get()) {
                assertEquals(normal, settingValue(title))
                assertFalse(viewerOptions().reverseTaps)
                val rows = visibleRows()
                assertSame(setting(title), rows[rows.indexOf(setting("페이지 이동")) + 1])
                openSetting(title).apply {
                    assertEquals(0, listView.checkedItemPosition)
                    assertEquals(listOf(normal, reversed), (0 until listView.count).map { listView.getItemAtPosition(it) })
                    press(AlertDialog.BUTTON_NEGATIVE)
                }
                assertFalse(viewerOptions().reverseTaps)
                selectOption(title, reversed)
                assertTrue(viewerOptions().reverseTaps)
                for (mode in listOf("드래그", "음량 버튼")) {
                    selectOption("페이지 이동", mode)
                    assertFalse(setting(title).isShown)
                    val visible = visibleRows()
                    assertSame(setting("애니메이션"), visible[visible.indexOf(setting("페이지 이동")) + 1])
                }
            }
            controller.recreate()
            with(controller.get()) {
                assertFalse(setting(title).isShown)
                selectOption("페이지 이동", "탭")
                assertTrue(setting(title).isShown)
                assertEquals(reversed, settingValue(title))
                openSetting(title).apply {
                    assertEquals(1, listView.checkedItemPosition)
                    press(AlertDialog.BUTTON_NEGATIVE)
                }
                selectOption("페이지 이동", "탭 + 드래그")
                assertTrue(setting(title).isShown)
                selectOption(title, normal)
                assertFalse(viewerOptions().reverseTaps)
            }
        }
    }

    @Test fun zipEncodingIsAvailableWithInnerNamesOffOrOnAndPersists() {
        val title = "압축파일명 인코딩"
        val choices = listOf("자동 감지" to ZipEncoding.AUTO, "UTF-8" to ZipEncoding.UTF8,
            "CP949" to ZipEncoding.CP949, "EUC-KR" to ZipEncoding.EUC_KR, "Shift-JIS" to ZipEncoding.SHIFT_JIS)
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                assertFalse(viewerOptions().showInnerName)
                assertTrue(setting(title).isShown)
                assertEquals("자동 감지", settingValue(title))
                assertEquals(ZipEncoding.AUTO, viewerOptions().zipEncoding)
                openSetting(title).apply {
                    assertEquals(0, listView.checkedItemPosition)
                    assertEquals(choices.map { it.first }, (0 until listView.count).map { listView.getItemAtPosition(it) })
                    press(AlertDialog.BUTTON_NEGATIVE)
                }
                for ((label, encoding) in choices) {
                    selectOption(title, label)
                    assertEquals(label, settingValue(title))
                    assertEquals(encoding, viewerOptions().zipEncoding)
                }
                selectOption("내부 파일명 표시", "ON")
                assertTrue(setting(title).isShown)
                assertEquals("Shift-JIS", settingValue(title))
                selectOption(title, "CP949")
            }
            controller.recreate()
            with(controller.get()) {
                assertTrue(viewerOptions().showInnerName)
                assertEquals(ZipEncoding.CP949, viewerOptions().zipEncoding)
                selectOption("내부 파일명 표시", "OFF")
                assertTrue(setting(title).isShown)
                assertEquals("CP949", settingValue(title))
                openSetting(title).apply {
                    assertEquals(2, listView.checkedItemPosition)
                    press(AlertDialog.BUTTON_NEGATIVE)
                }
            }
        }
    }

    @Test fun commonEffectsUpdateBothViewersAndKeepTheImageOptions() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                assertEquals("탭 + 드래그", settingValue("페이지 이동"))
                selectOption("페이지 이동", "음량 버튼")
                selectOption("애니메이션", "종이 넘김")
                assertEquals(PageInput.VOLUME, viewerOptions().pageInput)
                assertTrue(views().filterIsInstance<TextView>().any { it.text == getString(R.string.volume_description) })
                assertEquals(TurnEffect.PAPER, viewerOptions().textEffect)
                assertEquals(TurnEffect.PAPER, viewerOptions().imageEffect)
                assertEquals("종이 넘김", settingValue("애니메이션"))
                selectOption("화면 맞춤", "길이에 맞춤")
                selectOption("뷰어 내 정렬 방법", "무작위")
                assertEquals("OFF", settingValue("내부 파일명 표시"))
                assertFalse(viewerOptions().showInnerName)
                selectOption("내부 파일명 표시", "ON")
            }
            controller.recreate()
            with(controller.get()) {
                assertEquals("음량 버튼", settingValue("페이지 이동"))
                assertEquals(TurnEffect.PAPER, viewerOptions().textEffect)
                assertEquals(TurnEffect.PAPER, viewerOptions().imageEffect)
                assertEquals(ImageFit.HEIGHT, viewerOptions().imageFit)
                assertEquals(ImageOrder.RANDOM, viewerOptions().imageOrder)
                assertEquals("ON", settingValue("내부 파일명 표시"))
                assertTrue(viewerOptions().showInnerName)
                selectOption("내부 파일명 표시", "OFF")
                assertFalse(viewerOptions().showInnerName)
            }
        }
    }

    @Test @Config(sdk = [29, 34])
    fun hidingRecentsPersistsAndLegacyAndroidProtectsTheEntireWindow() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                openSetting("내용 감추기").apply {
                    control<Switch>().performClick()
                    press()
                }
                assertTrue(settings.getBoolean(HIDE_RECENTS, false))
            }
            controller.recreate()
            with(controller.get()) {
                assertEquals("사용 중", settingValue("내용 감추기"))
                assertEquals(android.os.Build.VERSION.SDK_INT < 33, window.attributes.flags and LayoutParams.FLAG_SECURE != 0)
                openSetting("내용 감추기").apply {
                    assertTrue(control<Switch>().isChecked)
                    control<Switch>().performClick()
                    press()
                }
                assertEquals(0, window.attributes.flags and LayoutParams.FLAG_SECURE)
                assertFalse(settings.getBoolean(HIDE_RECENTS, true))
            }
        }
    }
}
