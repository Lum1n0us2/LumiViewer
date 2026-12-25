package io.github.lumi.viewer

import android.app.Dialog
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams

internal const val ROTATION = "rotation"
internal const val SYSTEM_BRIGHTNESS = "systemBrightness"
internal const val BRIGHTNESS = "brightness"
internal const val FULLSCREEN = "fullscreen" // Boolean used by versions up to 0.3.2
internal const val SCREEN_MODE = "screenMode"
internal const val HIDE_RECENTS = "hideRecents"

internal enum class ScreenMode { SYSTEM, FULLSCREEN, IMMERSIVE }

internal fun SharedPreferences.screenMode(): ScreenMode =
    choice(SCREEN_MODE, if (getBoolean(FULLSCREEN, true)) ScreenMode.FULLSCREEN else ScreenMode.SYSTEM)

internal enum class Rotation(val orientation: Int) {
    SYSTEM(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED),
    SENSOR(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR),
    PORTRAIT(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
    LANDSCAPE(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
}

internal inline fun <reified T : Enum<T>> SharedPreferences.choice(key: String, fallback: T): T {
    val saved = getString(key, null)
    return enumValues<T>().firstOrNull { it.name == saved } ?: fallback
}

internal fun LumiActivity.applyDisplayPreferences() {
    val orientation = settings.choice(ROTATION, Rotation.SYSTEM).orientation
    if (requestedOrientation != orientation) requestedOrientation = orientation
    applyFullscreen()
    applyBrightness()
    val hide = hasAppPassword() || settings.getBoolean(HIDE_RECENTS, false)
    if (Build.VERSION.SDK_INT >= 33) {
        setRecentsScreenshotEnabled(!hide)
    } else if (hide) {
        window.addFlags(LayoutParams.FLAG_SECURE)
    } else {
        window.clearFlags(LayoutParams.FLAG_SECURE)
    }
}

internal fun LumiActivity.applyFullscreen() =
    window.setScreenMode(settings.screenMode(), readerWindow)

// Floating dialogs own their system bars but keep Android's normal dialog layout.
internal fun <T : Dialog> T.showAppDialog(): T = apply {
    show()
    window?.setScreenMode(context.settings.screenMode())
}

@Suppress("DEPRECATION")
internal fun Window.setScreenMode(mode: ScreenMode, reader: Boolean = false) {
    val cutoutMode = if (Build.VERSION.SDK_INT >= 30) LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    if (attributes.layoutInDisplayCutoutMode != cutoutMode) {
        attributes = attributes.apply { layoutInDisplayCutoutMode = cutoutMode }
    }
    if (Build.VERSION.SDK_INT >= 30) {
        // Request each bar explicitly, including when leaving immersive mode.
        val controller = decorView.windowInsetsController ?: return
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val status = WindowInsets.Type.statusBars()
        val nav = WindowInsets.Type.navigationBars()
        when (mode) {
            ScreenMode.SYSTEM -> controller.show(status or nav)
            ScreenMode.FULLSCREEN -> {
                controller.hide(status)
                controller.show(nav)
            }
            ScreenMode.IMMERSIVE -> controller.hide(status or nav)
        }
    } else {
        // Let the platform resize non-reader windows for the keyboard and navigation.
        val layout = if (reader) View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION else 0
        val full = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
        val hideBoth = full or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        val flags = (decorView.systemUiVisibility and hideBoth.inv()) or layout
        decorView.systemUiVisibility = when (mode) {
            ScreenMode.SYSTEM -> flags
            ScreenMode.FULLSCREEN -> flags or full
            ScreenMode.IMMERSIVE -> flags or hideBoth
        }
    }
    decorView.requestApplyInsets()
}

// Keep the top edge flush even when the status bar is transiently revealed.
// Side and bottom cutouts, the keyboard and a retained navigation bar still
// reserve their own edges. The reader uses stable dimensions for pagination.
@Suppress("DEPRECATION")
internal fun WindowInsets.screenPadding(mode: ScreenMode, reader: Boolean): Rect {
    val cutout = displayCutout
    val edges = Rect(cutout?.safeInsetLeft ?: 0, cutout?.safeInsetTop ?: 0,
        cutout?.safeInsetRight ?: 0, cutout?.safeInsetBottom ?: 0)
    if (Build.VERSION.SDK_INT >= 30) {
        val safe = getInsets(WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        val mask = when (mode) {
            ScreenMode.SYSTEM -> WindowInsets.Type.systemBars()
            ScreenMode.FULLSCREEN -> WindowInsets.Type.navigationBars()
            ScreenMode.IMMERSIVE -> 0
        }
        val bars = if (reader) getInsetsIgnoringVisibility(mask) else getInsets(mask)
        edges.left = maxOf(edges.left, safe.left, bars.left)
        edges.top = maxOf(edges.top, safe.top, bars.top)
        edges.right = maxOf(edges.right, safe.right, bars.right)
        edges.bottom = maxOf(edges.bottom, safe.bottom, bars.bottom)
    } else if (reader) {
        if (mode != ScreenMode.IMMERSIVE) {
            edges.left = maxOf(edges.left, stableInsetLeft)
            edges.right = maxOf(edges.right, stableInsetRight)
            edges.bottom = maxOf(edges.bottom, stableInsetBottom)
        }
        edges.top = maxOf(edges.top, stableInsetTop)
    }
    if (mode != ScreenMode.SYSTEM) edges.top = 0
    return edges
}

@Suppress("DEPRECATION")
internal fun Window.prepareAppScreen(root: View, header: ViewGroup? = null) {
    setSoftInputMode(LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    if (Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
    val controls = header?.topControls()
    root.setOnApplyWindowInsetsListener { view, insets ->
        val mode = view.context.settings.screenMode()
        val safe = insets.screenPadding(mode, reader = false)
        view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
        controls?.invoke(insets.topCutouts(mode))
        insets
    }
}

internal fun LumiActivity.applyBrightness() =
    window.setAppBrightness(settings.getBoolean(SYSTEM_BRIGHTNESS, true), settings.getInt(BRIGHTNESS, 50))

internal fun Window.setAppBrightness(system: Boolean, percent: Int) {
    val value = if (system) LayoutParams.BRIGHTNESS_OVERRIDE_NONE else percent.coerceIn(1, 100) / 100f
    val params = attributes
    if (params.screenBrightness != value) {
        params.screenBrightness = value
        attributes = params
    }
}
