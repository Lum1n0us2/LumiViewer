package io.github.lumi.viewer

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout

// Keep the page size independent of the controls. A tap must not repaginate text
// or move a zoomed image when the system bars reappear.
@Suppress("DEPRECATION")
internal fun Activity.setReaderScreen(
    body: View, header: View, footer: View, mode: ScreenMode, status: ReaderStatusBar? = null
): FrameLayout {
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
    val controls = (header as? ViewGroup)?.topControls()
    addBar(header, Gravity.TOP)
    addBar(footer, Gravity.BOTTOM)
    if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
    root.setOnApplyWindowInsetsListener { _, insets ->
        val safe = insets.screenPadding(mode, reader = true)
        root.setPadding(safe.left, safe.top, safe.right, safe.bottom)
        val holes = insets.topCutouts(mode)
        controls?.invoke(holes)
        status?.avoidCutout(holes)
        insets
    }
    setContentView(root)
    return root
}
