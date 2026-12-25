package io.github.lumi.viewer

import android.graphics.Insets
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams
import android.widget.Button
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@Suppress("DEPRECATION")
class AppFullscreenTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun Window.assertMode(mode: ScreenMode) {
        val status = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
        val both = status or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        val expected = when (mode) {
            ScreenMode.SYSTEM -> 0
            ScreenMode.FULLSCREEN -> status
            ScreenMode.IMMERSIVE -> both
        }
        assertEquals(mode.name, expected, decorView.systemUiVisibility and both)
        assertEquals(LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES, attributes.layoutInDisplayCutoutMode)
    }

    @Test fun selectingDisplayModeChangesSettingsAndItsDialogsImmediately() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                val display = getString(R.string.reader_display)
                window.assertMode(ScreenMode.FULLSCREEN)
                for ((label, mode) in listOf(
                    "시스템 상태바 표시" to ScreenMode.SYSTEM,
                    "전체화면 + 내비게이션 바 숨기기" to ScreenMode.IMMERSIVE,
                    "전체화면" to ScreenMode.FULLSCREEN
                )) {
                    selectOption(display, label)
                    window.assertMode(mode)
                    openSetting(getString(R.string.brightness)).apply {
                        window!!.assertMode(mode)
                        dismiss()
                    }
                    PasswordDialog(this, "stored", unlock = true) {}.showAppDialog().apply {
                        window!!.assertMode(mode)
                        dismiss()
                    }
                }
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                onWindowFocusChanged(true)
                window.assertMode(ScreenMode.FULLSCREEN)
                assertEquals(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR,
                    window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
            }
        }
    }

    @Test fun homeAndFoldersFollowThePreferenceWhenReturningFromSettings() {
        for (activity in listOf(MainActivity::class.java, BrowserActivity::class.java)) {
            Robolectric.buildActivity(activity).setup().use { controller ->
                val screen = controller.get()
                screen.window.assertMode(ScreenMode.FULLSCREEN)
                assertEquals(LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
                    screen.window.attributes.softInputMode and LayoutParams.SOFT_INPUT_MASK_ADJUST)
                for (mode in ScreenMode.entries) {
                    controller.pause()
                    screen.settings.edit().putString(SCREEN_MODE, mode.name).apply()
                    controller.resume()
                    screen.window.assertMode(mode)
                    val cutout = DisplayCutout(Insets.of(0, 22, 0, 0), null, Rect(90, 0, 110, 22), null, null)
                    val root = screen.window.page
                    root.dispatchApplyWindowInsets(WindowInsets.Builder().setDisplayCutout(cutout).build())
                    assertEquals(if (mode == ScreenMode.SYSTEM) 22 else 0, root.paddingTop)
                }
                screen.settings.edit().remove(SCREEN_MODE).apply()
            }
        }
    }

    private val Window.page get() = requireViewById<ViewGroup>(android.R.id.content).getChildAt(0)

    private fun View.applyInsets(mode: ScreenMode, keyboard: Int = 0, notch: Int = 22, transientBars: Boolean = false) {
        val status = WindowInsets.Type.statusBars()
        val navigation = WindowInsets.Type.navigationBars()
        val statusVisible = mode == ScreenMode.SYSTEM || transientBars
        val navVisible = mode != ScreenMode.IMMERSIVE || transientBars
        val statusSize = Insets.of(0, 30, 0, 0)
        val navSize = Insets.of(0, 0, 0, 44)
        val cutout = DisplayCutout(Insets.of(14, notch, 17, 11), Rect(0, 90, 14, 110),
            Rect(90, 0, 110, notch), Rect(343, 90, 360, 110), Rect(90, 629, 110, 640))
        dispatchApplyWindowInsets(WindowInsets.Builder()
            .setDisplayCutout(cutout)
            .setInsetsIgnoringVisibility(status, statusSize)
            .setInsetsIgnoringVisibility(navigation, navSize)
            .setInsets(status, if (statusVisible) statusSize else Insets.NONE).setVisible(status, statusVisible)
            .setInsets(navigation, if (navVisible) navSize else Insets.NONE).setVisible(navigation, navVisible)
            .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard))
            .setVisible(WindowInsets.Type.ime(), keyboard > 0)
            .build())
        assertEquals(mode.name, 14, paddingLeft)
        assertEquals(mode.name, 17, paddingRight)
        assertEquals(mode.name, if (mode == ScreenMode.SYSTEM) maxOf(30, notch) else 0, paddingTop)
        assertEquals(mode.name, maxOf(keyboard, if (mode == ScreenMode.IMMERSIVE) 11 else 44), paddingBottom)
    }

    @Test @Config(sdk = [34, 35])
    fun folderTabRowReachesTheTopOfTheWindowInBothFullscreenModes() {
        mountTestVolume(tmp.root)
        setAccess(false)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            val root = home.window.page
            val label = home.getString(R.string.folders)
            val found = arrayListOf<View>()
            root.findViewsWithText(found, label, View.FIND_VIEWS_WITH_TEXT)
            val row = found.filterIsInstance<Button>().single { it.text.toString() == label }.parent as View
            for (mode in ScreenMode.entries) {
                controller.pause()
                home.settings.edit().putString(SCREEN_MODE, mode.name).apply()
                controller.resume()
                root.applyInsets(mode, transientBars = true)
                root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 360, 640)
                val position = IntArray(2)
                row.getLocationInWindow(position)
                assertEquals(mode.name, if (mode == ScreenMode.SYSTEM) 30 else 0, position[1])
            }
        }
    }

    @Test @Config(sdk = [34, 35])
    fun appAndLockScreensProtectSideAndBottomCutoutsAndTheKeyboard() {
        mountTestVolume(tmp.root)
        setAccess(false)
        for (activity in listOf(SettingsActivity::class.java, BrowserActivity::class.java)) {
            Robolectric.buildActivity(activity).setup().use { controller ->
                val owner = controller.get()
                for (mode in ScreenMode.entries) {
                    owner.settings.edit().putString(SCREEN_MODE, mode.name).apply()
                    owner.applyDisplayPreferences()
                    val lock = PasswordDialog(owner, "stored", unlock = true) {}.showAppDialog()
                    try {
                        for (window in listOf(owner.window, checkNotNull(lock.window))) {
                            assertEquals(LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
                                window.attributes.layoutInDisplayCutoutMode)
                            if (mode != ScreenMode.SYSTEM) {
                                assertEquals(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                                    window.insetsController?.systemBarsBehavior)
                            }
                            window.page.applyInsets(mode)
                            window.page.applyInsets(mode, keyboard = 232)
                            window.page.applyInsets(mode, notch = 38, transientBars = true)
                        }
                    } finally {
                        lock.dismiss()
                    }
                }
            }
        }
    }
}
