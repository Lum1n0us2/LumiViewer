package io.github.lumi.viewer

import android.app.AlertDialog
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.TimeUnit

private fun View.settingLabels(): Sequence<TextView> = sequence {
    if (this@settingLabels is TextView) yield(this@settingLabels)
    if (this@settingLabels is ViewGroup)
        for (i in 0 until childCount) yieldAll(getChildAt(i).settingLabels())
}

private fun SettingsActivity.settingLabel(title: String, occurrence: Int): TextView =
    findViewById<View>(android.R.id.content).settingLabels()
        .filter { it.text.toString() == title }.elementAtOrNull(occurrence)
        ?: error("Missing setting '$title' at index $occurrence")

internal fun SettingsActivity.setting(title: String, occurrence: Int = 0): View =
    settingLabel(title, occurrence).parent.parent as LinearLayout

internal fun SettingsActivity.settingValue(title: String, occurrence: Int = 0): String =
    setting(title, occurrence).settingLabels().elementAt(1).text.toString()

internal fun SettingsActivity.assertSettingVisible(title: String, occurrence: Int = 0) {
    shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS)
    val label = settingLabel(title, occurrence)
    assertTrue("Expected '$title' in the viewport", label.isShown && label.getGlobalVisibleRect(Rect()))
}

internal fun SettingsActivity.openSetting(title: String, occurrence: Int = 0): AlertDialog {
    val row = setting(title, occurrence)
    row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
    assertTrue("Expected '$title' to be clickable", row.performClick())
    shadowOf(Looper.getMainLooper()).idle()
    return checkNotNull(ShadowAlertDialog.getLatestAlertDialog()).also {
        assertTrue("Missing '$title' dialog", it.isShowing)
    }
}

internal fun SettingsActivity.selectOption(title: String, choice: String, occurrence: Int = 0) {
    val dialog = openSetting(title, occurrence)
    val list = dialog.listView
    val index = (0 until list.count).firstOrNull { list.getItemAtPosition(it).toString() == choice }
        ?: error("Missing '$choice' in '$title'")
    val adapter = list.adapter
    list.performItemClick(adapter.getView(index, null, list), index, adapter.getItemId(index))
    shadowOf(Looper.getMainLooper()).idle()
    assertFalse("Choosing '$choice' should close '$title'", dialog.isShowing)
}
