package io.github.lumi.viewer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

private const val SECTION = "section"
private enum class Section(val title: Int, val weight: Float) {
    GENERAL(R.string.general, 0.68f),
    READER(R.string.reader_preferences, 1f),
    IMAGE(R.string.image_viewer, 1f),
    TEXT(R.string.text_viewer, 1.2f)
}

internal fun Activity.settingsButton(image: (() -> Boolean)? = null) =
    icon(R.drawable.settings, getString(R.string.settings)) {
        val section = when (image?.invoke()) {
            true -> Section.IMAGE
            false -> Section.TEXT
            null -> Section.GENERAL
        }
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(SECTION, section.name))
    }

class SettingsActivity : LumiActivity() {
    private val tabs = mutableMapOf<Section, Button>()
    private lateinit var scroll: ScrollView
    private lateinit var section: Section
    private var popup: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = column()
        val header = row().apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        header.addView(icon(R.drawable.back, getString(R.string.back)) { finish() })
        header.expand(label(getString(R.string.settings), 22, true).apply { isAccessibilityHeading = true })
        page.full(header)
        val bar = row()
        val config = resources.configuration
        val overflow = config.screenWidthDp < 320 || config.fontScale > 1.15f
        for (item in Section.entries) {
            val button = tab(item.title) { select(item) }.apply {
                if (config.screenWidthDp < 390) textSize = 14f
                if (overflow) setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            tabs[item] = button
            if (overflow) bar.addView(button)
            else bar.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, item.weight))
        }
        page.full(if (overflow) HorizontalScrollView(this).apply { addView(bar) } else bar)
        page.line()
        scroll = ScrollView(this)
        page.expand(scroll)
        setScreen(page)
        val name = state?.getString(SECTION) ?: intent.getStringExtra(SECTION)
        select(Section.entries.firstOrNull { it.name == name } ?: Section.GENERAL)
        if (state != null) scroll.post { scroll.scrollTo(0, state.getInt("scroll")) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(SECTION, section.name)
        outState.putInt("scroll", scroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        popup?.dismiss()
        popup = null
        super.onStop()
    }

    private fun select(selected: Section) {
        section = selected
        tabs.forEach { (item, button) -> button.markSelected(item == section) }
        tabs.getValue(section).let { button ->
            button.post { button.requestRectangleOnScreen(android.graphics.Rect(0, 0, button.width, button.height)) }
        }
        val options = viewerOptions()
        val panel = column().apply {
            val margin = dp(maxOf(20, (resources.configuration.screenWidthDp - 640) / 2))
            setPadding(margin, 0, margin, dp(32))
            when (section) {
                Section.GENERAL -> general(options)
                Section.READER -> reader(options)
                Section.IMAGE -> images(options)
                Section.TEXT -> text(options)
            }
        }
        scroll.removeAllViews()
        scroll.addView(panel)
        scroll.scrollTo(0, 0)
    }

    private fun LinearLayout.general(options: ViewerOptions) {
        picker(R.string.rotation, ROTATION, settings.choice(ROTATION, Rotation.SYSTEM), Rotation.entries,
            listOf(R.string.rotation_system, R.string.rotation_sensor, R.string.portrait, R.string.landscape)) {
            applyDisplayPreferences()
        }
        line()
        brightness()
        line()
        heading(R.string.reader_display, 16)
        full(choices(listOf(R.string.show_status_bar, R.string.fullscreen), if (options.fullscreen) 1 else 0) {
            settings.edit().putBoolean(FULLSCREEN, it == 1).apply()
        })
        line()
        fun status() = getString(if (hasAppPassword()) R.string.enabled else R.string.disabled)
        summary(R.string.lock_password, status()) { value ->
            editAppPassword {
                value.text = status()
                applyDisplayPreferences()
            }
        }
        line()
        summary(R.string.app_version, getString(R.string.version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
    }

    private fun LinearLayout.brightness() {
        val value = label("", 16).apply { setTextColor(getColor(R.color.link)) }
        full(row().apply {
            expand(label(getString(R.string.brightness), 17, true))
            addView(value)
        }, 16)
        val slider = SeekBar(this@SettingsActivity).apply {
            min = 1
            max = 100
            progress = settings.getInt(BRIGHTNESS, 50)
            minimumHeight = dp(48)
            contentDescription = getString(R.string.brightness)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!bar.isEnabled) return
                    value.text = getString(R.string.brightness_percent, progress)
                    settings.edit().putInt(BRIGHTNESS, progress).apply()
                    applyBrightness()
                }
            })
        }
        full(slider)
        fun sync(system: Boolean) {
            slider.isEnabled = !system
            value.text = if (system) "" else getString(R.string.brightness_percent, slider.progress)
        }
        full(CheckBox(this@SettingsActivity).apply {
            setText(R.string.brightness_system)
            setTextColor(getColor(R.color.ink))
            textSize = 16f
            minimumHeight = dp(48)
            isChecked = settings.getBoolean(SYSTEM_BRIGHTNESS, true)
            sync(isChecked)
            setOnCheckedChangeListener { _, checked ->
                settings.edit().putBoolean(SYSTEM_BRIGHTNESS, checked).apply()
                sync(checked)
                applyBrightness()
            }
        })
    }

    private fun LinearLayout.reader(options: ViewerOptions) {
        heading(R.string.page_input, 16)
        full(choices(listOf(R.string.tap, R.string.drag, R.string.tap_drag, R.string.volume), options.pageInput.ordinal) {
            settings.edit().putString(PAGE_INPUT, PageInput.entries[it].name).apply()
        })
        note(R.string.input_help)
        line()
        val shared = options.imageEffect.takeIf { it == options.textEffect }
        effects(shared, TEXT_EFFECT, IMAGE_EFFECT)
        note(R.string.animation_help)
        line()
        val locked = hasAppPassword()
        full(Switch(this@SettingsActivity).apply {
            setText(R.string.hide_recents)
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.ink))
            minimumHeight = dp(52)
            isChecked = locked || settings.getBoolean(HIDE_RECENTS, false)
            isEnabled = !locked
            setOnCheckedChangeListener { _, checked ->
                settings.edit().putBoolean(HIDE_RECENTS, checked).apply()
                applyDisplayPreferences()
            }
        }, 4)
        note(if (locked) R.string.hide_locked else R.string.hide_help)
        if (Build.VERSION.SDK_INT < 33) note(R.string.hide_legacy)
    }

    private fun LinearLayout.images(options: ViewerOptions) {
        picker(R.string.image_fit, IMAGE_FIT, options.imageFit, ImageFit.entries,
            listOf(R.string.fit_auto, R.string.fit_width, R.string.fit_height, R.string.fit_screen, R.string.fit_fill))
        line()
        picker(R.string.image_order, IMAGE_ORDER, options.imageOrder, ImageOrder.entries,
            listOf(R.string.order_random, R.string.order_ascending, R.string.order_descending))
        note(R.string.order_help)
        line()
        spreadOptions(WIDE, options.wide, R.string.spread_help, 16)
        line()
        effects(options.imageEffect, IMAGE_EFFECT)
        note(R.string.image_help)
    }

    private fun LinearLayout.text(options: ViewerOptions) {
        heading(R.string.text_mode, 16)
        full(choices(listOf(R.string.scroll_mode, R.string.page_mode), if (options.paged) 1 else 0) {
            settings.edit().putBoolean(PAGED, it == 1).apply()
        })
        note(R.string.text_help)
        line()
        full(fontRow(options.font), 8)
        line()
        effects(options.textEffect, TEXT_EFFECT)
        line()
        spreadOptions(TEXT_WIDE, options.textWide, R.string.text_spread_help, 16)
    }

    private fun LinearLayout.effects(selected: TurnEffect?, vararg keys: String) {
        heading(if (keys.size > 1) R.string.animation else R.string.effect, 16)
        val status = if (selected == null) label(getString(R.string.separate_effects), 14).also { full(it, 4) } else null
        val labels = TurnEffect.entries.map {
            when (it) {
                TurnEffect.NONE -> R.string.none
                TurnEffect.SLIDE -> R.string.slide
                TurnEffect.FADE -> R.string.fade
                TurnEffect.PAPER -> R.string.paper_turn
            }
        }
        full(choices(labels, selected?.ordinal ?: -1) {
            val editor = settings.edit()
            for (key in keys) editor.putString(key, TurnEffect.entries[it].name)
            editor.apply()
            status?.visibility = View.GONE
        })
    }

    private fun LinearLayout.summary(title: Int, current: String, click: ((TextView) -> Unit)? = null) {
        full(row().apply {
            minimumHeight = dp(64)
            val value = label(current, 16).apply {
                setTextColor(getColor(if (click == null) R.color.muted else R.color.link))
                maxWidth = dp(resources.configuration.screenWidthDp / 2)
            }
            expand(label(getString(title), 17, true))
            addView(value)
            if (click != null) {
                value.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.next, 0)
                pressable { click(value) }
            }
        })
    }

    private fun <T : Enum<T>> LinearLayout.picker(title: Int, key: String, current: T,
        values: List<T>, labels: List<Int>, onChange: () -> Unit = {}) {
        var index = current.ordinal
        val names = labels.map { getString(it) }.toTypedArray()
        summary(title, names[index]) { value ->
            popup = AlertDialog.Builder(this@SettingsActivity, dialogTheme)
                .setTitle(title)
                .setSingleChoiceItems(names, index) { dialog, which ->
                    dialog.dismiss()
                    index = which
                    value.text = names[which]
                    settings.edit().putString(key, values[which].name).apply()
                    onChange()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun LinearLayout.spreadOptions(key: String, enabled: Boolean, help: Int, gap: Int = 0) {
        heading(R.string.wide_mode, gap)
        full(choices(listOf(R.string.one_page, R.string.two_pages), if (enabled) 1 else 0) {
            settings.edit().putBoolean(key, it == 1).apply()
        })
        note(help)
    }

    private fun LinearLayout.heading(title: Int, gap: Int = 0) {
        full(label(getString(title), 17, true).apply { isAccessibilityHeading = true }, gap)
    }

    private fun LinearLayout.note(message: Int) {
        full(label(getString(message), 14).apply {
            setTextColor(getColor(R.color.muted))
            setLineSpacing(0f, 1.2f)
            setPadding(0, 0, 0, dp(16))
        }, 4)
    }

    private fun choices(labels: List<Int>, selected: Int, onChange: (Int) -> Unit) =
        RadioGroup(this).apply {
            val config = resources.configuration
            val minWidth = if (R.string.show_status_bar in labels) 380 else 340
            val sideBySide = labels.size == 2 && config.screenWidthDp >= minWidth * config.fontScale.coerceAtLeast(1f)
                && config.fontScale <= 1.15f
            orientation = if (sideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            labels.forEach { title ->
                addView(RadioButton(context).apply {
                    id = View.generateViewId()
                    setText(title)
                    textSize = 16f
                    setTextColor(getColor(R.color.ink))
                    minimumHeight = dp(48)
                    buttonTintList = ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(getColor(R.color.link), getColor(R.color.muted))
                    )
                }, RadioGroup.LayoutParams(
                    if (sideBySide) 0 else LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT, if (sideBySide) 1f else 0f
                ))
            }
            if (selected >= 0) check(getChildAt(selected).id)
            setOnCheckedChangeListener { group, id ->
                val index = group.indexOfChild(group.findViewById(id))
                if (index >= 0) onChange(index)
            }
        }

    private fun fontRow(initial: Int): LinearLayout {
        var font = initial
        val value = label("", 16, true).apply { gravity = Gravity.CENTER }
        fun button(delta: Int) = label(if (delta > 0) "가+" else "가−", 16, true).apply {
            contentDescription = getString(if (delta > 0) R.string.larger else R.string.smaller)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            gravity = Gravity.CENTER
        }
        val smaller = button(-2)
        val larger = button(2)
        fun adjust(delta: Int) {
            font = (font + delta).coerceIn(12, 36)
            if (delta != 0) settings.edit().putInt("font", font).apply()
            value.text = getString(R.string.font_value, font)
            smaller.isEnabled = font > 12
            larger.isEnabled = font < 36
            smaller.alpha = if (smaller.isEnabled) 1f else 0.35f
            larger.alpha = if (larger.isEnabled) 1f else 0.35f
        }
        smaller.pressable { adjust(-2) }
        larger.pressable { adjust(2) }
        adjust(0)
        return row().apply {
            setPadding(0, 0, 0, dp(8))
            expand(label(getString(R.string.font_size), 17, true))
            addView(smaller)
            addView(value)
            addView(larger)
        }
    }
}
