package io.github.lumi.viewer

import android.content.Context

internal const val TEXT_EFFECT = "textEffect"
internal const val IMAGE_EFFECT = "imageEffect"
internal const val PAGED = "paged"
internal const val WIDE = "wide"
internal const val TEXT_WIDE = "textWide"
internal const val PAGE_INPUT = "pageInput"
internal const val IMAGE_FIT = "imageFit"
internal const val IMAGE_ORDER = "imageOrder"

internal data class ViewerOptions(
    val font: Int,
    val paged: Boolean,
    val wide: Boolean,
    val textEffect: TurnEffect,
    val imageEffect: TurnEffect,
    val textWide: Boolean = true,
    val pageInput: PageInput = PageInput.BOTH,
    val imageFit: ImageFit = ImageFit.AUTO,
    val imageOrder: ImageOrder = ImageOrder.ASCENDING,
    val fullscreen: Boolean = true
)

internal fun Context.viewerOptions() = with(settings) {
    ViewerOptions(
        getInt("font", 18).coerceIn(12, 36),
        getBoolean(PAGED, false),
        getBoolean(WIDE, true),
        choice(TEXT_EFFECT, TurnEffect.SLIDE),
        choice(IMAGE_EFFECT, TurnEffect.SLIDE),
        getBoolean(TEXT_WIDE, true),
        choice(PAGE_INPUT, PageInput.BOTH),
        choice(IMAGE_FIT, ImageFit.AUTO),
        choice(IMAGE_ORDER, ImageOrder.ASCENDING),
        getBoolean(FULLSCREEN, true)
    )
}
