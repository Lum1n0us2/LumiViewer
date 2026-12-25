package io.github.lumi.viewer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView

private const val IMAGE_TAB = "imageTab"
private const val TEXT_EFFECT = "textEffect"
private const val IMAGE_EFFECT = "imageEffect"
private const val PAGED = "paged"
private const val WIDE = "wide"
private const val TEXT_WIDE = "textWide"

internal data class ViewerOptions(
    val font: Int,
    val paged: Boolean,
    val wide: Boolean,
    val textEffect: TurnEffect,
    val imageEffect: TurnEffect,
    val textWide: Boolean = true
)

internal fun Context.viewerOptions(): ViewerOptions {
    fun effect(key: String): TurnEffect {
        val saved = settings.getString(key, null)
        return TurnEffect.entries.find { it.name == saved } ?: TurnEffect.SLIDE
    }
    return ViewerOptions(settings.getInt("font", 18).coerceIn(12, 36),
        settings.getBoolean(PAGED, false), settings.getBoolean(WIDE, true),
        effect(TEXT_EFFECT), effect(IMAGE_EFFECT), settings.getBoolean(TEXT_WIDE, true))
}

internal fun Activity.settingsButton(image: () -> Boolean = { false }) =
    icon(R.drawable.settings, getString(R.string.settings)) {
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(IMAGE_TAB, image()))
    }

class SettingsActivity : LumiActivity() {
    private lateinit var textTab: Button
    private lateinit var imageTab: Button
    private lateinit var scroll: ScrollView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = column()
        val header = row().apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        header.addView(icon(R.drawable.back, getString(R.string.back)) { finish() })
        header.expand(label(getString(R.string.settings), 22, true).apply { isAccessibilityHeading = true })
        page.full(header)
        textTab = tab(R.string.text_viewer) { select(false) }
        imageTab = tab(R.string.image_viewer) { select(true) }
        page.full(row().apply {
            expand(textTab)
            expand(imageTab)
        })
        page.line()
        scroll = ScrollView(this)
        page.expand(scroll)
        setScreen(page)
        select(state?.getBoolean(IMAGE_TAB) ?: intent.getBooleanExtra(IMAGE_TAB, false))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(IMAGE_TAB, imageTab.isSelected)
        super.onSaveInstanceState(outState)
    }

    private fun select(image: Boolean) {
        imageTab.markSelected(image)
        textTab.markSelected(!image)
        val options = viewerOptions()
        val panel = column().apply {
            setPadding(dp(20), dp(20), dp(20), dp(32))
            if (image) {
                spreadOptions(WIDE, options.wide, R.string.spread_help)
            } else {
                heading(R.string.text_mode)
                full(choices(listOf(R.string.scroll_mode, R.string.page_mode), if (options.paged) 1 else 0) {
                    settings.edit().putBoolean(PAGED, it == 1).apply()
                })
                note(R.string.text_help)
                line()
                full(fontRow(options.font), 8)
            }
            line()
            heading(R.string.effect, 16)
            val selected = if (image) options.imageEffect else options.textEffect
            val effects = TurnEffect.entries
            val labels = effects.map {
                when (it) {
                    TurnEffect.NONE -> R.string.none
                    TurnEffect.SLIDE -> R.string.slide
                    TurnEffect.FADE -> R.string.fade
                    TurnEffect.PAPER -> R.string.paper_turn
                }
            }
            full(choices(labels, effects.indexOf(selected)) {
                settings.edit().putString(if (image) IMAGE_EFFECT else TEXT_EFFECT, effects[it].name).apply()
            })
            if (image) {
                note(R.string.image_help)
            } else {
                line()
                spreadOptions(TEXT_WIDE, options.textWide, R.string.text_spread_help, 16)
            }
        }
        scroll.removeAllViews()
        scroll.addView(panel)
        scroll.scrollTo(0, 0)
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
            val sideBySide = labels.size == 2 && config.screenWidthDp >= 340 && config.fontScale <= 1.15f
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
            check(getChildAt(selected).id)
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
