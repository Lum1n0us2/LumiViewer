package io.github.lumi.viewer

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout

internal fun spreadSize(enabled: Boolean, width: Int, height: Int, density: Float, count: Int? = null): Int =
    if (enabled && (count == null || count >= 2) && width > height && height > 0 &&
        density > 0 && width >= 600f * density) 2 else 1

internal fun spreadStart(index: Int, size: Int): Int {
    require(size in 1..2)
    return index.coerceAtLeast(0) / size * size
}

internal class FacingPages(context: Context) : LinearLayout(context)

// The name preference can change while a zoomed image stays on screen.
internal fun View.updateImageNames(first: Int, name: (Int) -> String) {
    fun describe(view: View, index: Int) {
        if (view is ZoomView) view.contentDescription = "${name(index)}, ${index + 1}페이지"
    }
    if (this is FacingPages) {
        for (i in 0 until childCount) describe(getChildAt(i), first + i)
    } else describe(this, first)
}

internal fun spreadView(
    context: Context,
    pages: List<Result<Drawable>>,
    name: (Int) -> String,
    first: Int,
    onPage: (Int) -> Unit,
    errorView: (Throwable) -> View,
    onToggle: () -> Unit,
    fit: ImageFit = ImageFit.AUTO
): View {
    require(pages.size in 1..2)
    fun page(index: Int, alignment: Int): View {
        val image = pages[index].getOrElse { return errorView(it) }
        return ZoomView(context, alignment).apply {
            this.onPage = onPage
            this.onToggle = onToggle
            fitMode = fit
            setImageDrawable(image)
        }
    }
    val view = if (pages.size == 1) page(0, Gravity.CENTER_HORIZONTAL) else FacingPages(context).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        // Keep a pinch crossing the spine on the page where it began.
        isMotionEventSplittingEnabled = false
        addView(page(0, Gravity.END), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        addView(page(1, Gravity.START), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    }
    view.updateImageNames(first, name)
    return view
}
