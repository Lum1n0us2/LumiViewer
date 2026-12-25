package io.github.lumi.viewer

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ImageButton
import android.widget.TextView
import kotlin.math.ceil

internal fun WindowInsets.topCutouts(mode: ScreenMode): List<Rect> {
    val cutout = displayCutout ?: return emptyList()
    if (mode == ScreenMode.SYSTEM || cutout.safeInsetTop == 0) return emptyList()
    return cutout.boundingRects.filter { it.top < cutout.safeInsetTop }
}

// Leave the whole touch target in place. Only move a label or icon that would
// actually be covered by the camera, never the entire toolbar.
internal fun ViewGroup.topControls(): (List<Rect>) -> Unit {
    // Deliver updates from the root even when Android consumes empty insets
    // before they can reach a child (e.g. after rotating away from a notch).
    val handlers = mutableListOf<(List<Rect>) -> Unit>()
    for (i in 0 until childCount) {
        val child = getChildAt(i)
        when (child) {
            is ViewGroup -> handlers += child.topControls()
            is TextView, is ImageButton -> handlers += child.avoidTopCamera()
        }
    }
    return { bounds -> handlers.forEach { it(bounds) } }
}

private fun View.avoidTopCamera(): (List<Rect>) -> Unit {
    val initial = Rect(paddingLeft, paddingTop, paddingRight, paddingBottom)
    val offset = IntArray(2)
    val gap = context.dp(if (this is ImageButton) 1 else 3)
    // Extra padding must not widen one icon at the expense of the next.
    if (this is ImageButton && layoutParams.width == ViewGroup.LayoutParams.WRAP_CONTENT) {
        layoutParams.width = maxOf(minimumWidth, (drawable?.intrinsicWidth ?: 0) + paddingLeft + paddingRight)
    }
    var cutouts = emptyList<Rect>()
    fun adjust() {
        getLocationOnScreen(offset)
        val x = offset[0]
        val hole = cutouts.firstOrNull { it.right > x && it.left < x + width }
        if (hole == null) {
            setPadding(initial.left, initial.top, initial.right, initial.bottom)
            return
        }
        val before = (hole.left - gap - x).coerceIn(0, width)
        val after = (x + width - hole.right - gap).coerceIn(0, width)
        if (this is ImageButton) {
            // Fit the icon beside a punch hole even on a 320dp screen.
            // The touch target keeps its full width.
            val size = minOf(drawable?.intrinsicWidth ?: 0, maxOf(before, after))
            if (size >= context.dp(18)) {
                val centered = (width - size) / 2
                val left = if (after > before) maxOf(centered, width - after) else minOf(centered, before - size)
                setPadding(left, initial.top, width - left - size, initial.bottom)
            } else {
                setPadding(initial.left, hole.bottom + gap, initial.right, gap)
            }
            return
        }
        if (this !is TextView) return
        val needed = ceil(paint.measureText(text.toString())).toInt().coerceAtMost(width)
        when {
            before >= after && before >= needed ->
                setPadding(initial.left, initial.top, maxOf(initial.right, width - before), initial.bottom)
            after >= needed ->
                setPadding(maxOf(initial.left, width - after), initial.top, initial.right, initial.bottom)
            else -> setPadding(initial.left, hole.bottom + gap, initial.right, gap)
        }
    }
    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (cutouts.isNotEmpty()) adjust() }
    return { bounds ->
        cutouts = bounds
        if (width > 0 || bounds.isEmpty()) adjust()
    }
}
