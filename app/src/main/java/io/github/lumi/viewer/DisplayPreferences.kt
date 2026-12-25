package io.github.lumi.viewer

import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.Window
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
