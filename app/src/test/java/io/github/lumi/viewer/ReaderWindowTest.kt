package io.github.lumi.viewer

import android.app.Activity
import android.graphics.Insets
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35])
class ReaderWindowTest {
    @Test fun onlyVisibleBarsReserveSpaceAndTransientBarsNeverResizeThePage() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val screen = controller.get()
            val cutout = DisplayCutout(Insets.of(0, 25, 0, 0), null, Rect(90, 0, 110, 25), null, null)
            val status = WindowInsets.Type.statusBars()
            val nav = WindowInsets.Type.navigationBars()
            for (mode in ScreenMode.entries) {
                val header = View(screen)
                val footer = View(screen)
                val root = screen.setReaderScreen(View(screen), header, footer, mode)
                screen.window.setScreenMode(mode, reader = true)
                assertEquals(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                    screen.window.insetsController?.systemBarsBehavior)
                for (visible in listOf(false, true)) {
                    val top = Insets.of(0, 30, 0, 0)
                    val bottom = Insets.of(0, 0, 0, 45)
                    root.dispatchApplyWindowInsets(WindowInsets.Builder()
                        .setDisplayCutout(cutout)
                        .setInsetsIgnoringVisibility(status, top)
                        .setInsetsIgnoringVisibility(nav, bottom)
                        .setInsets(status, if (visible) top else Insets.NONE)
                        .setInsets(nav, if (visible) bottom else Insets.NONE)
                        .setVisible(nav or status, visible).build())
                    assertEquals(if (mode == ScreenMode.SYSTEM) 30 else 0, root.paddingTop)
                    assertEquals(if (mode == ScreenMode.IMMERSIVE) 0 else 45, root.paddingBottom)
                    assertEquals(screen.dp(4), header.paddingTop)
                    assertEquals(screen.dp(4), footer.paddingBottom)
                }
            }
        }
    }

    @Test fun landscapeProtectsSideCameraAndReservesOnlyTheRetainedNavigationEdge() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val screen = controller.get()
            val cutout = DisplayCutout(Insets.of(23, 0, 0, 0), Rect(0, 150, 23, 172), null, null, null)
            for (mode in ScreenMode.entries) {
                val root = screen.setReaderScreen(View(screen), View(screen), View(screen), mode)
                root.dispatchApplyWindowInsets(WindowInsets.Builder()
                    .setDisplayCutout(cutout)
                    .setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 42, 0))
                    .build())
                assertEquals(23, root.paddingLeft)
                assertEquals(if (mode == ScreenMode.IMMERSIVE) 0 else 42, root.paddingRight)
                assertEquals(0, root.paddingTop)
            }
        }
    }

    @Test @Config(sdk = [29])
    @Suppress("DEPRECATION")
    fun legacyImmersiveModeKeepsLayoutStableAndPreservesBarColors() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val window = controller.get().window
            val decor = window.decorView
            val light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            val stable = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or light
            val full = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            decor.systemUiVisibility = light
            window.setScreenMode(ScreenMode.IMMERSIVE, reader = true)
            assertEquals(stable or full or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION, decor.systemUiVisibility)
            window.setScreenMode(ScreenMode.FULLSCREEN, reader = true)
            assertEquals(stable or full, decor.systemUiVisibility)
            window.setScreenMode(ScreenMode.SYSTEM, reader = true)
            assertEquals(stable, decor.systemUiVisibility)
            val cutout = DisplayCutout(Insets.of(0, 30, 0, 0), null, Rect(90, 0, 110, 30), null, null)
            val insets = WindowInsets.Builder().setDisplayCutout(cutout)
                .setStableInsets(Insets.of(0, 32, 0, 48)).build()
            assertEquals(Rect(0, 32, 0, 48), insets.screenPadding(ScreenMode.SYSTEM, reader = true))
            assertEquals(Rect(0, 0, 0, 48), insets.screenPadding(ScreenMode.FULLSCREEN, reader = true))
            assertEquals(Rect(), insets.screenPadding(ScreenMode.IMMERSIVE, reader = true))
        }
    }
}
