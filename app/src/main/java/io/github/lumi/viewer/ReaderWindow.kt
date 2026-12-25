package io.github.lumi.viewer

import android.app.Activity
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout

// Keep the page size independent of the controls. A tap must not repaginate text
// or move a zoomed image when the system bars reappear.
@Suppress("DEPRECATION")
internal fun Activity.setReaderScreen(body: View, header: View, footer: View, fullscreen: Boolean = true): FrameLayout {
    val root = FrameLayout(this)
    root.addView(body, MATCH_PARENT, MATCH_PARENT)
    val pad = dp(4)
    fun addBar(bar: View, gravity: Int) {
        bar.setBackgroundColor(getColor(R.color.paper))
        bar.foreground = LayerDrawable(arrayOf(ColorDrawable(getColor(R.color.rule)))).apply {
            setLayerHeight(0, dp(1))
            val edge = if (gravity == Gravity.TOP) Gravity.BOTTOM else Gravity.TOP
            setLayerGravity(0, edge or Gravity.FILL_HORIZONTAL)
        }
        bar.setPadding(pad, pad, pad, pad)
        bar.isClickable = true
        bar.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        bar.visibility = View.GONE
        root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, gravity))
    }
    addBar(header, Gravity.TOP)
    addBar(footer, Gravity.BOTTOM)
    if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
    root.setOnApplyWindowInsetsListener { _, insets ->
        val cutout = insets.displayCutout
        val left = cutout?.safeInsetLeft ?: 0
        val top = cutout?.safeInsetTop ?: 0
        val right = cutout?.safeInsetRight ?: 0
        val bottom = cutout?.safeInsetBottom ?: 0
        val bars = if (Build.VERSION.SDK_INT >= 30) {
            val safe = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
            Rect(safe.left, safe.top, safe.right, safe.bottom)
        } else {
            Rect(insets.stableInsetLeft, insets.stableInsetTop, insets.stableInsetRight, insets.stableInsetBottom)
        }
        if (fullscreen) root.setPadding(left, top, right, bottom)
        else root.setPadding(maxOf(left, bars.left), maxOf(top, bars.top),
            maxOf(right, bars.right), maxOf(bottom, bars.bottom))
        val start = pad + (bars.left - root.paddingLeft).coerceAtLeast(0)
        val end = pad + (bars.right - root.paddingRight).coerceAtLeast(0)
        header.setPadding(start, pad + (bars.top - root.paddingTop).coerceAtLeast(0), end, pad)
        footer.setPadding(start, pad, end, pad + (bars.bottom - root.paddingBottom).coerceAtLeast(0))
        insets
    }
    setContentView(root)
    return root
}

@Suppress("DEPRECATION")
internal fun Window.showReaderBars(visible: Boolean) {
    if (Build.VERSION.SDK_INT >= 30) {
        val controller = insetsController ?: return
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) controller.show(WindowInsets.Type.systemBars())
        else controller.hide(WindowInsets.Type.systemBars())
    } else {
        val layout = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val hidden = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        val flags = decorView.systemUiVisibility or layout
        decorView.systemUiVisibility = if (visible) flags and hidden.inv() else flags or hidden
    }
}
