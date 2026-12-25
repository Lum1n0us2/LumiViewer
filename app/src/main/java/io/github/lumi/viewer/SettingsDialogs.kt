package io.github.lumi.viewer

import android.app.AlertDialog
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch

internal fun Window.limitSettingsWidth() {
    if (context.resources.configuration.screenWidthDp > 512) setLayout(context.dp(512), WRAP_CONTENT)
}

internal class SettingsDialogs(
    private val owner: SettingsActivity,
    private val refresh: () -> Unit
) {
    private var current: AlertDialog? = null

    fun dismiss() {
        current?.dismiss()
        current = null
    }

    private fun builder(title: Int) = with(owner) {
        val heading = column().apply {
            full(label(getString(title), 20, true).apply {
                setTextColor(getColor(R.color.link))
                isAccessibilityHeading = true
                setPadding(dp(20), dp(18), dp(20), dp(16))
            })
            addView(View(owner).apply { setBackgroundColor(getColor(R.color.link)) }, MATCH_PARENT, dp(1))
        }
        AlertDialog.Builder(owner, R.style.SettingsDialog)
            .setTitle(title)
            .setCustomTitle(heading)
    }

    private fun AlertDialog.Builder.open() = create().showAppDialog().also { it.window?.limitSettingsWidth() }

    fun choose(title: Int, options: List<String>, selected: Int, save: (Int) -> Unit) = with(owner) {
        val dialog = builder(title)
        val adapter = ArrayAdapter(dialog.context, R.layout.setting_option, options)
        current = dialog.setSingleChoiceItems(adapter, selected) { sheet, index ->
            sheet.dismiss()
            save(index)
            refresh()
        }.setNegativeButton(R.string.settings_cancel, null)
            .open().apply {
                listView.divider = ColorDrawable(getColor(R.color.rule))
                listView.dividerHeight = 1
            }
    }

    private fun edit(title: Int, content: View, save: () -> Unit): AlertDialog {
        val scroll = ScrollView(owner).apply {
            val pad = owner.dp(20)
            setPadding(pad, owner.dp(12), pad, 0)
            addView(content)
        }
        return builder(title)
            .setView(scroll)
            .setNegativeButton(R.string.settings_cancel, null)
            .setPositiveButton(R.string.settings_confirm) { _, _ ->
                save()
                refresh()
            }.open().also { current = it }
    }

    fun brightness() = with(owner) {
        val value = label("", 16, true).apply { gravity = Gravity.CENTER }
        val slider = SeekBar(owner).apply {
            min = 1
            max = 100
            progress = settings.getInt(BRIGHTNESS, 50)
            minimumHeight = dp(48)
            contentDescription = getString(R.string.brightness)
        }
        val system = CheckBox(owner).apply {
            setText(R.string.brightness_system)
            setTextColor(getColor(R.color.ink))
            textSize = 16f
            minimumHeight = dp(48)
            isChecked = settings.getBoolean(SYSTEM_BRIGHTNESS, true)
        }
        val panel = column().apply {
            full(value)
            full(slider)
            full(system)
        }
        val dialog = edit(R.string.brightness, panel) {
            settings.edit().putBoolean(SYSTEM_BRIGHTNESS, system.isChecked)
                .putInt(BRIGHTNESS, slider.progress).apply()
        }
        fun preview() {
            slider.isEnabled = !system.isChecked
            value.text = if (system.isChecked) getString(R.string.rotation_system)
                else getString(R.string.brightness_percent, slider.progress)
            // Preview in the top window. The activity keeps its saved brightness until confirmation.
            dialog.window?.setAppBrightness(system.isChecked, slider.progress)
        }
        dialog.setOnDismissListener { applyBrightness() }
        system.setOnCheckedChangeListener { _, _ -> preview() }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) = preview()
        })
        preview()
    }

    fun font(): Unit = with(owner) {
        var size = viewerOptions().font
        val sample = label(getString(R.string.font_preview)).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(72)
        }
        val value = label("", 16, true).apply { gravity = Gravity.CENTER }
        fun button(title: String, description: Int) = label(title, 18, true).apply {
            contentDescription = getString(description)
            gravity = Gravity.CENTER
            minimumWidth = dp(56)
            minimumHeight = dp(48)
        }
        val smaller = button("가−", R.string.smaller)
        val larger = button("가+", R.string.larger)
        fun adjust(delta: Int) {
            size = (size + delta).coerceIn(12, 36)
            value.text = getString(R.string.font_value, size)
            sample.textSize = size.toFloat()
            smaller.isEnabled = size > 12
            larger.isEnabled = size < 36
            smaller.alpha = if (smaller.isEnabled) 1f else 0.35f
            larger.alpha = if (larger.isEnabled) 1f else 0.35f
        }
        smaller.pressable { adjust(-2) }
        larger.pressable { adjust(2) }
        adjust(0)
        val panel = column().apply {
            full(sample)
            full(row().apply {
                addView(smaller)
                expand(value)
                addView(larger)
            })
        }
        edit(R.string.font_size, panel) { settings.edit().putInt("font", size).apply() }
    }

    fun privacy(): Unit = with(owner) {
        val locked = hasAppPassword()
        val toggle = Switch(owner).apply {
            setText(R.string.hide_preview)
            textSize = 16f
            setTextColor(getColor(R.color.ink))
            minimumHeight = dp(48)
            isChecked = locked || settings.getBoolean(HIDE_RECENTS, false)
            isEnabled = !locked
        }
        val panel = column().apply {
            full(toggle)
            fun warning(message: Int) {
                full(label(getString(message), 15).apply {
                    setTextColor(getColor(R.color.muted))
                    setLineSpacing(0f, 1.2f)
                }, 4)
            }
            if (locked) warning(R.string.hide_locked)
            if (Build.VERSION.SDK_INT < 33) warning(R.string.hide_legacy)
        }
        edit(R.string.hide_recents, panel) {
            if (!locked) {
                settings.edit().putBoolean(HIDE_RECENTS, toggle.isChecked).apply()
                applyDisplayPreferences()
            }
        }
    }
}
