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
    @Test fun visibleSystemBarsReservePageSpaceOnce() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val screen = controller.get()
            val header = View(screen)
            val footer = View(screen)
            val root = screen.setReaderScreen(View(screen), header, footer, fullscreen = false)
            val size = Insets.of(0, 30, 12, 45)
            root.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsetsIgnoringVisibility(WindowInsets.Type.systemBars(), size).build())
            assertEquals(30, root.paddingTop)
            assertEquals(45, root.paddingBottom)
            assertEquals(12, root.paddingRight)
            assertEquals(screen.dp(4), header.paddingTop)
            assertEquals(screen.dp(4), footer.paddingBottom)
        }
    }

    @Test fun barsReserveSpaceOnlyWithinTheOverlays() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val screen = controller.get()
            val header = View(screen)
            val footer = View(screen)
            val root = screen.setReaderScreen(View(screen), header, footer)
            screen.window.setAppFullscreen(true, reader = true)
            assertEquals(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                screen.window.insetsController?.systemBarsBehavior)
            for (visible in listOf(false, true)) {
                screen.window.setAppFullscreen(!visible, reader = true)
                val bars = WindowInsets.Type.systemBars()
                val size = Insets.of(0, 30, 12, 45)
                root.dispatchApplyWindowInsets(WindowInsets.Builder()
                    .setInsetsIgnoringVisibility(bars, size)
                    .setInsets(bars, if (visible) size else Insets.NONE)
                    .setVisible(bars, visible).build())
                assertEquals(0, root.paddingTop + root.paddingBottom + root.paddingRight)
                assertEquals(screen.dp(4) + 30, header.paddingTop)
                assertEquals(screen.dp(4) + 45, footer.paddingBottom)
                assertEquals(screen.dp(4) + 12, header.paddingRight)
                assertEquals(header.paddingRight, footer.paddingRight)
            }
            val cutout = DisplayCutout(Insets.of(0, 25, 0, 0), null, Rect(90, 0, 110, 25), null, null)
            root.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setDisplayCutout(cutout)
                .setInsetsIgnoringVisibility(WindowInsets.Type.systemBars(), Insets.of(0, 30, 0, 45))
                .build())
            assertEquals(25, root.paddingTop)
            assertEquals(screen.dp(4) + 5, header.paddingTop)
            assertEquals(screen.dp(4) + 45, footer.paddingBottom)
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
            val hidden = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            decor.systemUiVisibility = light
            window.setAppFullscreen(true, reader = true)
            assertEquals(stable or hidden, decor.systemUiVisibility)
            window.setAppFullscreen(false, reader = true)
            assertEquals(stable, decor.systemUiVisibility)
        }
    }
}
