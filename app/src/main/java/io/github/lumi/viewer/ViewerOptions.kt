package io.github.lumi.viewer

import android.content.Context
import android.content.SharedPreferences

internal const val TEXT_EFFECT = "textEffect"
internal const val IMAGE_EFFECT = "imageEffect"
internal const val PAGED = "paged"
internal const val WIDE = "wide"
internal const val TEXT_WIDE = "textWide"
internal const val PAGE_INPUT = "pageInput"
internal const val REVERSE_TAPS = "reverseTaps"
internal const val IMAGE_FIT = "imageFit"
internal const val IMAGE_ORDER = "imageOrder"
internal const val SHOW_INNER_NAME = "showInnerName"
internal const val ZIP_ENCODING = "zipEncoding"
internal const val STATUS_BAR = "statusBar"

// Date, size and extension sorts are local to one reading session.
internal val imageOrderChoices = listOf(
    ImageOrder.ASK to R.string.order_ask,
    ImageOrder.RANDOM to R.string.order_random,
    ImageOrder.ASCENDING to R.string.order_ascending,
    ImageOrder.DESCENDING to R.string.order_descending
)

internal fun SharedPreferences.imageOrderPreference(): ImageOrder {
    val saved = choice(IMAGE_ORDER, ImageOrder.ASCENDING)
    return if (imageOrderChoices.any { it.first == saved }) saved else ImageOrder.ASCENDING
}

internal enum class StatusMode(
    val label: Int,
    val clock: Boolean = false,
    val filename: Boolean = false,
    val pages: Boolean = false,
    val progress: Boolean = false
) {
    HIDDEN(R.string.status_hidden),
    CLOCK(R.string.status_clock, clock = true),
    FILE(R.string.status_file, filename = true),
    PAGE(R.string.status_page, pages = true),
    PROGRESS(R.string.status_progress, progress = true),
    CLOCK_PAGE(R.string.status_clock_page, clock = true, pages = true),
    CLOCK_PROGRESS(R.string.status_clock_progress, clock = true, progress = true),
    FILE_PAGE(R.string.status_file_page, filename = true, pages = true),
    FILE_PROGRESS(R.string.status_file_progress, filename = true, progress = true),
    FILE_PAGE_PROGRESS(R.string.status_file_page_progress, filename = true, pages = true, progress = true),
    CLOCK_FILE_PAGE(R.string.status_clock_file_page, clock = true, filename = true, pages = true)
}

internal data class ViewerOptions(
    val font: Int,
    val paged: Boolean,
    val wide: Boolean,
    val textEffect: TurnEffect,
    val imageEffect: TurnEffect,
    val textWide: Boolean = true,
    val pageInput: PageInput = PageInput.BOTH,
    val reverseTaps: Boolean = false,
    val imageFit: ImageFit = ImageFit.AUTO,
    val imageOrder: ImageOrder = ImageOrder.ASCENDING,
    val screenMode: ScreenMode = ScreenMode.FULLSCREEN,
    val statusMode: StatusMode = StatusMode.CLOCK_FILE_PAGE,
    val showInnerName: Boolean = false,
    val zipEncoding: ZipEncoding = ZipEncoding.AUTO
)

internal fun Context.zipEncoding() = settings.choice(ZIP_ENCODING, ZipEncoding.AUTO)

internal fun Context.viewerOptions() = with(settings) {
    ViewerOptions(
        getInt("font", 18).coerceIn(12, 36),
        getBoolean(PAGED, false),
        getBoolean(WIDE, true),
        choice(TEXT_EFFECT, TurnEffect.SLIDE),
        choice(IMAGE_EFFECT, TurnEffect.SLIDE),
        getBoolean(TEXT_WIDE, true),
        choice(PAGE_INPUT, PageInput.BOTH),
        getBoolean(REVERSE_TAPS, false),
        choice(IMAGE_FIT, ImageFit.AUTO),
        imageOrderPreference(),
        screenMode(),
        choice(STATUS_BAR, StatusMode.CLOCK_FILE_PAGE),
        getBoolean(SHOW_INNER_NAME, false),
        zipEncoding()
    )
}
