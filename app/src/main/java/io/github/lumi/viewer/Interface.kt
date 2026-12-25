package io.github.lumi.viewer

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal val Context.settings get() = getSharedPreferences("reader", Context.MODE_PRIVATE)
internal val Context.dark get() = resources.configuration.uiMode and
    Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
internal val Context.dialogTheme get() = if (dark) android.R.style.Theme_Material_Dialog_Alert
    else android.R.style.Theme_Material_Light_Dialog_Alert

abstract class LumiActivity : Activity() {
    internal val appLock = AppLock(this)
    protected val appLocked get() = appLock.locked

    protected fun whenUnlocked(action: () -> Unit) = appLock.whenUnlocked(action)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDisplayPreferences()
    }

    override fun onStart() {
        super.onStart()
        appLock.start()
    }

    override fun onResume() {
        super.onResume()
        applyDisplayPreferences()
    }

    override fun onStop() {
        appLock.stop()
        super.onStop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        appLocked || super.dispatchKeyEvent(event)

    override fun attachBaseContext(base: Context) {
        val mode = base.settings.getInt("theme", 0)
        if (mode == 0) return super.attachBaseContext(base)
        val config = Configuration(base.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    @Suppress("DEPRECATION")
    fun setScreen(view: View) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            view.setOnApplyWindowInsetsListener { root, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        setContentView(view)
    }
}

internal fun Context.dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun Context.label(value: CharSequence, size: Int = 16, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(getColor(R.color.ink))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

internal fun View.pressable(fill: Int = Color.TRANSPARENT, clicked: () -> Unit) {
    val ripple = if (context.dark || fill != Color.TRANSPARENT) 0x44ffffff else 0x240066ff
    background = RippleDrawable(ColorStateList.valueOf(ripple), ColorDrawable(fill), ColorDrawable(Color.WHITE))
    isFocusable = true
    setOnClickListener { clicked() }
}

internal fun Context.icon(image: Int, description: String, clicked: () -> Unit) =
    ImageButton(this).apply {
        setImageResource(image)
        contentDescription = description
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        pressable(clicked = clicked)
    }

internal fun Context.action(title: Int, clicked: () -> Unit) = Button(this).apply {
    setText(title)
    textSize = 17f
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(Color.WHITE)
    isAllCaps = false
    stateListAnimator = null
    elevation = 0f
    pressable(getColor(R.color.blue), clicked)
    setPadding(dp(20), dp(14), dp(20), dp(14))
    minimumHeight = dp(56)
}

internal fun Context.tab(title: Int, clicked: () -> Unit) = Button(this).apply {
    setText(title)
    textSize = 16f
    isAllCaps = false
    stateListAnimator = null
    elevation = 0f
    minimumHeight = dp(52)
    pressable(clicked = clicked)
    setPadding(0, dp(8), 0, dp(8))
}

internal fun Button.markSelected(active: Boolean) {
    isSelected = active
    setTextColor(context.getColor(if (active) R.color.link else R.color.muted))
    typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    foreground = if (active) LayerDrawable(arrayOf(ColorDrawable(context.getColor(R.color.link)))).apply {
        setLayerHeight(0, context.dp(3))
        setLayerGravity(0, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
    } else null
}

internal fun LinearLayout.line() {
    addView(View(context).apply { setBackgroundColor(context.getColor(R.color.rule)) }, MATCH_PARENT, 1)
}

internal fun LinearLayout.full(child: View, gap: Int = 0) {
    addView(child, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = context.dp(gap)
    })
}

internal fun LinearLayout.expand(child: View) {
    val vertical = orientation == LinearLayout.VERTICAL
    addView(child, LinearLayout.LayoutParams(
        if (vertical) MATCH_PARENT else 0, if (vertical) 0 else WRAP_CONTENT, 1f
    ))
}
