package io.github.lumi.viewer

import android.app.Dialog
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams

internal const val ROTATION = "rotation"
internal const val SYSTEM_BRIGHTNESS = "systemBrightness"
internal const val BRIGHTNESS = "brightness"
internal const val FULLSCREEN = "fullscreen"
internal const val HIDE_RECENTS = "hideRecents"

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
    window.setAppFullscreen(settings.getBoolean(FULLSCREEN, true), readerWindow)

// Dialogs have their own focused window. Apply the same policy once it is attached,
// while keeping the platform's floating layout, margins and keyboard handling.
internal fun <T : Dialog> T.showAppDialog(): T = apply {
    show()
    window?.setAppFullscreen(context.settings.getBoolean(FULLSCREEN, true))
}

@Suppress("DEPRECATION")
internal fun Window.setAppFullscreen(enabled: Boolean, reader: Boolean = false) {
    if (Build.VERSION.SDK_INT >= 30) {
        // onCreate can run before PhoneWindow has installed its decor.
        val controller = decorView.windowInsetsController ?: return
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) controller.hide(WindowInsets.Type.systemBars())
        else controller.show(WindowInsets.Type.systemBars())
    } else {
        // Only the reader lays out behind the bars on older Android. Other screens
        // rely on the window manager to resize around the keyboard and system bars.
        val layout = if (reader) View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION else 0
        val hidden = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        val flags = decorView.systemUiVisibility or layout
        decorView.systemUiVisibility = if (enabled) flags or hidden else flags and hidden.inv()
    }
}

@Suppress("DEPRECATION")
internal fun Window.prepareAppScreen(root: View) {
    setSoftInputMode(LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    if (Build.VERSION.SDK_INT < 30) {
        attributes = attributes.apply { layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER }
        return
    }
    setDecorFitsSystemWindows(false)
    root.setOnApplyWindowInsetsListener { view, insets ->
        val safe = insets.getInsets(WindowInsets.Type.systemBars() or
            WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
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
