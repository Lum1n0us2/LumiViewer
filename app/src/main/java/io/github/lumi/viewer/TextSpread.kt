package io.github.lumi.viewer

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout

internal fun textSpreadView(
    context: Context,
    pages: List<ReadingChapter>,
    first: Int,
    size: Int,
    font: Int,
    onPage: (Int) -> Unit
): View {
    require(first in pages.indices && size in 1..2)
    fun page(index: Int) = TextPageFrame(context, onPage).apply {
        addView(pages[index].pageView(context, font), MATCH_PARENT, MATCH_PARENT)
    }
    if (size == 1 || first == pages.lastIndex) return page(first)
    return FacingPages(context).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        isMotionEventSplittingEnabled = false
        for (index in first..first + 1) {
            addView(page(index), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }
        // Draw over the gutter so both pages keep the width used for pagination.
        foreground = LayerDrawable(arrayOf(ColorDrawable(context.getColor(R.color.rule)))).apply {
            setLayerWidth(0, 1)
            setLayerGravity(0, Gravity.CENTER_HORIZONTAL or Gravity.FILL_VERTICAL)
            setLayerInset(0, 0, context.dp(16), 0, context.dp(16))
        }
    }
}
