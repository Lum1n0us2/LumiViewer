package io.github.lumi.viewer

import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsTest {
    private fun View.all(): Sequence<View> = sequence {
        yield(this@all)
        if (this@all is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).all())
    }

    private fun SettingsActivity.views() = findViewById<View>(android.R.id.content).all()
    private fun SettingsActivity.label(name: String) =
        views().filterIsInstance<TextView>().first { it.text.toString() == name }

    private fun SettingsActivity.pick(title: String, name: String) {
        assertTrue((label(title).parent as View).performClick())
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val list = dialog.listView
        val index = (0 until list.count).first { list.getItemAtPosition(it).toString() == name }
        list.performItemClick(list.adapter.getView(index, null, list), index, index.toLong())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
        assertTrue(label(name).isShown)
    }

    @Test fun generalControlsAffectTheWindowAndRestoreSystemDefaults() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                val version = label("${BuildConfig.VERSION_NAME} (v${BuildConfig.VERSION_CODE})")
                assertFalse(version.isClickable || (version.parent as View).isClickable)
                assertTrue(viewerOptions().fullscreen)
                label("시스템 상태바 표시").performClick()
                val slider = views().filterIsInstance<SeekBar>().single()
                assertFalse(slider.isEnabled)
                label("시스템 밝기 연동").performClick()
                assertTrue(slider.isEnabled)
                slider.progress = 34
                assertEquals(0.34f, window.attributes.screenBrightness, 0.001f)
                assertTrue(label("34%").isShown)
                pick("화면 회전", "자동(센서)")
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, requestedOrientation)
            }
            controller.recreate()
            with(controller.get()) {
                assertEquals(0.34f, window.attributes.screenBrightness, 0.001f)
                assertFalse(viewerOptions().fullscreen)
                assertTrue((label("시스템 상태바 표시") as RadioButton).isChecked)
                label("시스템 밝기 연동").performClick()
                assertEquals(LayoutParams.BRIGHTNESS_OVERRIDE_NONE, window.attributes.screenBrightness, 0f)
                pick("화면 회전", "세로")
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, requestedOrientation)
                pick("화면 회전", "가로")
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, requestedOrientation)
                pick("화면 회전", "시스템 연동")
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, requestedOrientation)
            }
        }
    }

    @Test fun commonEffectsUpdateBothViewersAndAllowOverrides() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                label("뷰어 공통").performClick()
                assertTrue((label("탭 + 드래그") as RadioButton).isChecked)
                label("음량 버튼").performClick()
                label("종이 넘김").performClick()
                assertEquals(PageInput.VOLUME, viewerOptions().pageInput)
                assertEquals(TurnEffect.PAPER, viewerOptions().textEffect)
                assertEquals(TurnEffect.PAPER, viewerOptions().imageEffect)
                label("그림 뷰어").performClick()
                label("페이드").performClick()
                pick("화면 맞춤", "길이에 맞춤")
                pick("뷰어 내 정렬 방법", "무작위")
                label("뷰어 공통").performClick()
                assertTrue(label("뷰어별 설정").isShown)
                assertFalse((label("페이드") as RadioButton).isChecked)
                label("슬라이드").performClick()
            }
            controller.recreate()
            with(controller.get()) {
                assertTrue(label("뷰어 공통").isSelected)
                assertTrue((label("음량 버튼") as RadioButton).isChecked)
                assertEquals(TurnEffect.SLIDE, viewerOptions().textEffect)
                assertEquals(TurnEffect.SLIDE, viewerOptions().imageEffect)
                assertEquals(ImageFit.HEIGHT, viewerOptions().imageFit)
                assertEquals(ImageOrder.RANDOM, viewerOptions().imageOrder)
            }
        }
    }

    @Test @Config(sdk = [29, 34])
    fun hidingRecentsPersistsAndLegacyAndroidProtectsTheEntireWindow() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                label("뷰어 공통").performClick()
                label("내용 감추기").performClick()
                assertTrue(settings.getBoolean(HIDE_RECENTS, false))
            }
            controller.recreate()
            with(controller.get()) {
                assertTrue((label("내용 감추기") as Switch).isChecked)
                assertEquals(android.os.Build.VERSION.SDK_INT < 33, window.attributes.flags and LayoutParams.FLAG_SECURE != 0)
                label("내용 감추기").performClick()
                assertEquals(0, window.attributes.flags and LayoutParams.FLAG_SECURE)
                assertFalse(settings.getBoolean(HIDE_RECENTS, true))
            }
        }
    }
}
