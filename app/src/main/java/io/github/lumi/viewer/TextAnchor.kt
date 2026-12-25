package io.github.lumi.viewer

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView

// Chapter coordinates use UTF-16 offsets, with one unit per picture. The inset
// is measured from the line or picture top and is negative in the preceding gap.
internal data class TextAnchor(val offset: Int, val inset: Int = 0)

private val ReadingChapter.units: Int
    get() = blocks.sumOf { if (it is ReadingBlock.Text) it.value.length else 1 }

internal fun List<ReadingChapter>.pageAnchor(leaf: Int): TextAnchor {
    if (isEmpty()) return TextAnchor(0)
    var offset = 0
    for (i in 0 until leaf.coerceIn(0, lastIndex)) offset += this[i].units
    return TextAnchor(offset)
}

internal fun List<ReadingChapter>.pageFor(anchor: TextAnchor): Int {
    var remaining = anchor.offset
    for ((i, page) in withIndex()) {
        val size = page.units
        if (remaining < size) return i
        remaining -= size
    }
    return lastIndex.coerceAtLeast(0)
}

// ReadingChapter.view wraps its column in a centering frame. Use the actual
// laid-out children so styled text, margins and scaled images need no remeasurement.
private inline fun ScrollView.visitBlocks(visit: (view: View, top: Int, start: Int, end: Int) -> Unit): Int {
    val frame = getChildAt(0) as? ViewGroup ?: return 0
    val column = frame.getChildAt(0) as? ViewGroup ?: return 0
    var offset = 0
    for (i in 0 until column.childCount) {
        val view = column.getChildAt(i)
        val size = if (view is TextView) view.text.length else 1
        if (size == 0) continue
        visit(view, frame.top + column.top + view.top, offset, offset + size)
        offset += size
    }
    return offset
}

private val ScrollView.maxScroll: Int
    get() = ((getChildAt(0)?.height ?: 0) - height + paddingTop + paddingBottom).coerceAtLeast(0)

internal fun ScrollView.scrollAnchor(): TextAnchor {
    val y = scrollY.coerceIn(0, maxScroll)
    val length = visitBlocks { view, top, start, end ->
        if (y >= top + view.height) return@visitBlocks
        if (view !is TextView) return TextAnchor(start, y - top)
        val layout = view.layout ?: return TextAnchor(start, y - top)
        val relativeY = y - top - view.totalPaddingTop
        val line = layout.getLineForVertical(relativeY)
        val offset = start + layout.getLineStart(line)
        // The empty line after a trailing newline shares the next block's offset.
        if (offset < end) return TextAnchor(offset, relativeY - layout.getLineTop(line))
    }
    // A short viewport can start inside the chapter's bottom padding.
    return TextAnchor(length, y - maxScroll)
}

internal fun ScrollView.scrollFor(anchor: TextAnchor): Int {
    if (anchor.offset < 0) return 0
    val limit = maxScroll
    val length = visitBlocks { view, top, start, end ->
        if (anchor.offset >= end) return@visitBlocks
        var origin = top
        var height = view.height
        if (view is TextView) {
            view.layout?.let { layout ->
                val line = layout.getLineForOffset(anchor.offset - start)
                origin += view.totalPaddingTop + layout.getLineTop(line)
                height = layout.getLineBottom(line) - layout.getLineTop(line)
            }
        }
        // Keep at least one pixel of the original line visible after shrinking the font.
        val inset = anchor.inset.coerceAtMost((height - 1).coerceAtLeast(0))
        return (origin + inset).coerceIn(0, limit)
    }
    return if (anchor.offset == length) (limit + anchor.inset.coerceAtMost(0)).coerceAtLeast(0) else limit
}
