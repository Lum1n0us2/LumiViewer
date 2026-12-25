package io.github.lumi.viewer

import android.view.View

internal enum class PageInput {
    TAP, DRAG, BOTH, VOLUME;

    val allowsTap get() = this == TAP || this == BOTH
    val allowsDrag get() = this == DRAG || this == BOTH
}

// Resolve the setting at gesture time, including on both pages of a spread.
// Returning from settings need not recreate the page or discard its zoom.
internal val View.readerPageInput: PageInput
    get() {
        val host = (parent as? FacingPages)?.parent ?: parent
        return (host as? PaperSurface)?.pageInput ?: PageInput.BOTH
    }
