package io.github.lumi.viewer

import android.app.Activity
import android.content.Intent
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView

private const val SECTION = "section"
private const val SCROLL = "scroll"

internal fun Activity.settingsButton(image: (() -> Boolean)? = null) =
    icon(R.drawable.settings, getString(R.string.settings)) {
        val section = when (image?.invoke()) {
            true -> R.string.image_viewer
            false -> R.string.text_viewer
            null -> R.string.general
        }
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(SECTION, section))
    }

class SettingsActivity : LumiActivity() {
    private lateinit var scroll: ScrollView
    private val dialogs = SettingsDialogs(this, ::refresh)
    private val summaries = mutableListOf<() -> Unit>()
    private val headings = mutableMapOf<Int, View>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = column()
        val header = row().apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        header.addView(icon(R.drawable.back, getString(R.string.back)) { finish() })
        header.expand(label(getString(R.string.settings), 22, true).apply { isAccessibilityHeading = true })
        page.full(header)
        val panel = column().apply {
            val margin = dp(((resources.configuration.screenWidthDp - 720) / 2).coerceAtLeast(0))
            setPadding(margin, 0, margin, dp(16))
            general()
            reader()
            images()
            text()
        }
        scroll = ScrollView(this).apply { addView(panel) }
        page.expand(scroll)
        setScreen(page, header)
        val section = intent.getIntExtra(SECTION, R.string.general)
        scroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                scroll.removeOnLayoutChangeListener(this)
                scroll.scrollTo(0, state?.getInt(SCROLL) ?: headings[section]?.top ?: 0)
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(SCROLL, scroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStop() {
        dialogs.dismiss()
        super.onStop()
    }

    // Locking the app also changes the privacy summary.
    private fun refresh() = summaries.forEach { it() }

    private fun LinearLayout.general() {
        heading(R.string.general)
        field(R.string.app_version, R.string.version_description, { getString(R.string.version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) })
        enumChoice(R.string.rotation, R.string.rotation_description, ROTATION, Rotation.entries, Rotation.SYSTEM,
            listOf(R.string.rotation_system, R.string.rotation_sensor, R.string.portrait, R.string.landscape))
        field(R.string.brightness, R.string.brightness_description, {
            if (settings.getBoolean(SYSTEM_BRIGHTNESS, true)) getString(R.string.rotation_system)
            else getString(R.string.brightness_percent, settings.getInt(BRIGHTNESS, 50))
        }, dialogs::brightness)
        choice(R.string.reader_display, R.string.display_description,
            listOf(R.string.show_status_bar, R.string.fullscreen, R.string.immersive),
            { settings.screenMode().ordinal }) {
            settings.edit().putString(SCREEN_MODE, ScreenMode.entries[it].name).apply()
            applyFullscreen()
        }
        enumChoice(R.string.status_bar, R.string.status_description, STATUS_BAR, StatusMode.entries,
            StatusMode.CLOCK_FILE_PAGE, StatusMode.entries.map { it.label })
        // Preserve differing pre-0.3.2 preferences until the first shared selection.
        choice(R.string.wide_mode, R.string.wide_description, listOf(R.string.one_page, R.string.two_pages), {
            val wide = settings.getBoolean(WIDE, true)
            if (wide != settings.getBoolean(TEXT_WIDE, true)) -1 else if (wide) 1 else 0
        }) {
            settings.edit().putBoolean(WIDE, it == 1).putBoolean(TEXT_WIDE, it == 1).apply()
        }
        field(R.string.lock_password, R.string.password_description, { status(hasAppPassword()) }) {
            editAppPassword {
                applyDisplayPreferences()
                refresh()
            }
        }
    }

    private fun LinearLayout.reader() {
        heading(R.string.reader_preferences)
        enumChoice(R.string.page_input, R.string.input_description, PAGE_INPUT, PageInput.entries, PageInput.BOTH,
            listOf(R.string.tap, R.string.drag, R.string.tap_drag, R.string.volume))
        full(column().apply {
            toggle(R.string.tap_direction, R.string.tap_direction_description, REVERSE_TAPS, false,
                R.string.tap_next_right, R.string.tap_next_left)
            summaries += {
                visibility = if (settings.choice(PAGE_INPUT, PageInput.BOTH).allowsTap) View.VISIBLE else View.GONE
            }
        })
        choice(R.string.animation, R.string.animation_description,
            listOf(R.string.none, R.string.slide, R.string.fade, R.string.paper_turn), {
                val effect = settings.choice(TEXT_EFFECT, TurnEffect.SLIDE)
                if (effect == settings.choice(IMAGE_EFFECT, TurnEffect.SLIDE)) effect.ordinal else -1
            }) {
            val effect = TurnEffect.entries[it].name
            settings.edit().putString(TEXT_EFFECT, effect).putString(IMAGE_EFFECT, effect).apply()
        }
        field(R.string.hide_recents, R.string.privacy_description, {
            status(hasAppPassword() || settings.getBoolean(HIDE_RECENTS, false))
        }, dialogs::privacy)
    }

    private fun LinearLayout.images() {
        heading(R.string.image_viewer)
        enumChoice(R.string.image_fit, R.string.fit_description, IMAGE_FIT, ImageFit.entries, ImageFit.AUTO,
            listOf(R.string.fit_auto, R.string.fit_width, R.string.fit_height, R.string.fit_screen, R.string.fit_fill))
        choice(R.string.image_order, R.string.order_description, imageOrderChoices.map { it.second }, {
            val order = settings.imageOrderPreference()
            imageOrderChoices.indexOfFirst { it.first == order }
        }) {
            settings.edit().putString(IMAGE_ORDER, imageOrderChoices[it].first.name).apply()
        }
        toggle(R.string.show_inner_name, R.string.inner_name_description, SHOW_INNER_NAME, false,
            R.string.option_off, R.string.option_on)
        enumChoice(R.string.zip_encoding, R.string.zip_encoding_description, ZIP_ENCODING, ZipEncoding.entries,
            ZipEncoding.AUTO, listOf(R.string.encoding_auto, R.string.encoding_utf8, R.string.encoding_cp949,
                R.string.encoding_euc_kr, R.string.encoding_shift_jis))
    }

    private fun LinearLayout.text() {
        heading(R.string.text_viewer)
        toggle(R.string.text_mode, R.string.mode_description, PAGED, false, R.string.scroll_mode, R.string.page_mode)
        field(R.string.font_size, R.string.font_description, { getString(R.string.font_value, viewerOptions().font) }, dialogs::font)
    }

    private fun status(enabled: Boolean) = getString(if (enabled) R.string.enabled else R.string.disabled)

    private fun LinearLayout.heading(title: Int) {
        val heading = label(getString(title), 15, true).apply {
            setBackgroundColor(getColor(R.color.settings_section))
            setTextColor(getColor(R.color.muted))
            isAccessibilityHeading = true
            gravity = Gravity.CENTER
            minimumHeight = dp(40)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        headings[title] = heading
        full(heading)
    }

    private fun LinearLayout.field(title: Int, description: Int, current: () -> String, open: (() -> Unit)? = null) {
        val config = resources.configuration
        val stacked = config.screenWidthDp / config.fontScale < (when (title) {
            R.string.status_bar, R.string.tap_direction -> 350
            R.string.reader_display -> 365
            else -> 310
        })
        val name = label(getString(title), 16, true)
        val value = label("", 15).apply {
            setTextColor(getColor(if (open == null) R.color.muted else R.color.link))
            if (open != null) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.setting_next, 0)
                compoundDrawablePadding = dp(8)
            }
        }
        val detail = label("", 14).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
            }
            setTextColor(getColor(R.color.muted))
            setLineSpacing(0f, 1.12f)
        }
        summaries += {
            value.text = current()
            detail.setText(when {
                title == R.string.hide_recents && hasAppPassword() -> R.string.hide_locked
                title == R.string.page_input && settings.choice(PAGE_INPUT, PageInput.BOTH) == PageInput.VOLUME ->
                    R.string.volume_description
                title == R.string.image_order && settings.imageOrderPreference() == ImageOrder.ASK ->
                    R.string.order_ask_description
                else -> description
            })
        }
        full(column().apply {
            minimumHeight = dp(68)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(16), dp(12))
            full(row().apply {
                if (stacked) {
                    orientation = LinearLayout.VERTICAL
                    full(name)
                    full(value.apply { gravity = Gravity.END }, 4)
                } else {
                    expand(name)
                    addView(value)
                }
            })
            full(detail, 4)
            if (open != null) pressable(clicked = open)
        })
        line()
    }

    private fun LinearLayout.choice(title: Int, description: Int, labels: List<Int>, selected: () -> Int,
        save: (Int) -> Unit) {
        val names = labels.map { getString(it) }
        field(title, description, { names.getOrNull(selected()) ?: getString(R.string.separate_values) }) {
            dialogs.choose(title, names, selected(), save)
        }
    }

    private fun LinearLayout.toggle(title: Int, description: Int, key: String, default: Boolean, off: Int, on: Int) {
        choice(title, description, listOf(off, on), { if (settings.getBoolean(key, default)) 1 else 0 }) {
            settings.edit().putBoolean(key, it == 1).apply()
        }
    }

    private inline fun <reified T : Enum<T>> LinearLayout.enumChoice(title: Int, description: Int, key: String, values: List<T>,
        default: T, labels: List<Int>) {
        choice(title, description, labels, { settings.choice(key, default).ordinal }) {
            settings.edit().putString(key, values[it].name).apply()
            if (key == ROTATION) applyDisplayPreferences()
        }
    }
}
