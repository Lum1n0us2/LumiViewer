package io.github.lumi.viewer

import android.graphics.Insets
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@Suppress("DEPRECATION")
class AppFullscreenTest {
    private fun Window.assertFullscreen(enabled: Boolean) {
        val hidden = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        assertEquals(if (enabled) hidden else 0, decorView.systemUiVisibility and hidden)
    }

    @Test fun selectingDisplayModeChangesSettingsAndItsDialogsImmediately() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            with(controller.get()) {
                val display = getString(R.string.reader_display)
                window.assertFullscreen(true)
                openSetting(getString(R.string.rotation)).apply {
                    window!!.assertFullscreen(true)
                    dismiss()
                }
                selectOption(display, getString(R.string.show_status_bar))
                window.assertFullscreen(false)
                openSetting(getString(R.string.brightness)).apply {
                    window!!.assertFullscreen(false)
                    dismiss()
                }
                selectOption(display, getString(R.string.fullscreen))
                window.assertFullscreen(true)
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                onWindowFocusChanged(true)
                window.assertFullscreen(true)
                assertEquals(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR,
                    window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
            }
        }
    }

    @Test fun homeAndFoldersFollowThePreferenceWhenReturningFromSettings() {
        for (activity in listOf(MainActivity::class.java, BrowserActivity::class.java)) {
            Robolectric.buildActivity(activity).setup().use { controller ->
                val screen = controller.get()
                screen.window.assertFullscreen(true)
                assertEquals(LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER,
                    screen.window.attributes.layoutInDisplayCutoutMode)
                assertEquals(LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
                    screen.window.attributes.softInputMode and LayoutParams.SOFT_INPUT_MASK_ADJUST)
                controller.pause()
                screen.settings.edit().putBoolean(FULLSCREEN, false).apply()
                controller.resume()
                screen.window.assertFullscreen(false)
                screen.settings.edit().remove(FULLSCREEN).apply()
            }
        }
    }

    @Test @Config(sdk = [34, 35])
    fun appAndLockScreensProtectTheCutoutAndKeyboardWhenBarsAreHidden() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            val owner = controller.get()
            val lock = PasswordDialog(owner, "stored", unlock = true) {}.showAppDialog()
            try {
                for (window in listOf(owner.window, checkNotNull(lock.window))) {
                    assertEquals(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                        window.insetsController?.systemBarsBehavior)
                    val root = window.requireViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                    fun update(bars: Insets, keyboard: Int) {
                        root.dispatchApplyWindowInsets(WindowInsets.Builder()
                            .setInsets(WindowInsets.Type.systemBars(), bars)
                            .setInsets(WindowInsets.Type.displayCutout(), Insets.of(14, 22, 0, 0))
                            .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard)).build())
                        assertEquals(14, root.paddingLeft)
                        assertEquals(maxOf(22, bars.top), root.paddingTop)
                        assertEquals(maxOf(keyboard, bars.bottom), root.paddingBottom)
                    }
                    update(Insets.NONE, 0)
                    update(Insets.NONE, 232)
                    update(Insets.of(0, 30, 0, 44), 232)
                    update(Insets.of(0, 30, 0, 44), 0)
                }
            } finally {
                lock.dismiss()
            }
        }
    }
}
