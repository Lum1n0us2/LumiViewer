package io.github.lumi.viewer

import android.content.Context
import android.graphics.Paint
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.Layout
import android.text.PrecomputedText
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import kotlin.math.roundToInt

// The API 28 SDK exposes the same line-breaking modes through Layout.
private val simpleBreakStrategy: Int
    get() = if (Build.VERSION.SDK_INT >= 29) LineBreaker.BREAK_STRATEGY_SIMPLE else Layout.BREAK_STRATEGY_SIMPLE

internal fun ReadingChapter.pageView(context: Context, fontSp: Int): View =
    contentView(context, fontSp, requireNotNull(page))

internal data class PageBox(
    val width: Int,
    val height: Int,
    val inset: Int,
    val gap: Int,
    val scale: Float = 1f
) {
    fun pictureHeight(picture: ReadingBlock.Picture): Int {
        val bitmap = picture.bitmap
        return (bitmap.height.toDouble() * width / bitmap.width).roundToInt().coerceIn(1, height)
    }

    fun paint(context: Context, fontSp: Int): TextPaint {
        val metrics = context.resources.displayMetrics
        return TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            density = metrics.density
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSp.toFloat(), metrics) * scale
            textLocales = context.resources.configuration.locales
        }
    }

    fun configure(view: TextView, fontSp: Int) {
        view.textMetricsParams = PrecomputedText.Params.Builder(paint(view.context, fontSp))
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setBreakStrategy(simpleBreakStrategy)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
        view.includeFontPadding = true
        view.isFallbackLineSpacing = true
        if (Build.VERSION.SDK_INT >= 35) {
            view.setLocalePreferredLineHeightForMinimumUsed(false)
            view.setUseBoundsForWidth(false)
        }
    }
}

private fun ReadingBlock.Text.slice(start: Int, end: Int): ReadingBlock.Text {
    if (start == 0 && end == value.length) return this
    val clipped = styles.mapNotNull { style ->
        val left = maxOf(start, style.start)
        val right = minOf(end, style.end)
        if (left >= right) null else ReadingStyle(left - start, right - start, style.tag)
    }
    return ReadingBlock.Text(value.substring(start, end), clipped)
}

internal fun ReadingChapter.paginate(
    context: Context, fontSp: Int, width: Int, height: Int
): List<ReadingChapter> {
    val density = context.resources.displayMetrics.density
    val side = minOf((24 * density).roundToInt(), width / 8)
    val inset = minOf((16 * density).roundToInt(), height / 10)
    val columnWidth = minOf(width - 2 * side, (minOf(720, fontSp * 36) * density).roundToInt())
    val box = PageBox(columnWidth.coerceAtLeast(1), (height - 2 * inset).coerceAtLeast(1),
        inset, (16 * density).roundToInt())
    val paint = box.paint(context, fontSp)
    val pages = mutableListOf<ReadingChapter>()
    val parts = mutableListOf<ReadingBlock>()
    var used = 0

    fun available() = box.height - used - if (parts.isEmpty()) 0 else box.gap

    fun append(block: ReadingBlock, blockHeight: Int) {
        if (parts.isNotEmpty()) used += box.gap
        parts.add(block)
        used += blockHeight
    }

    fun finish() {
        if (parts.isNotEmpty()) pages.add(ReadingChapter(parts.toList(), box))
        parts.clear()
        used = 0
    }

    fun measure(block: ReadingBlock.Text, metrics: TextPaint = paint): StaticLayout {
        val text = block.styledText()
        return StaticLayout.Builder.obtain(text, 0, text.length, metrics, box.width)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setBreakStrategy(simpleBreakStrategy)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(true)
            .setUseLineSpacingFromFallbacks(true)
            .setLineSpacing(0f, LINE_SPACING)
            .build()
    }

    for (block in blocks) {
        if (block is ReadingBlock.Picture) {
            val pictureHeight = box.pictureHeight(block)
            if (pictureHeight > available()) finish()
            append(block, pictureHeight)
            continue
        }
        if (block !is ReadingBlock.Text || block.value.isEmpty()) continue
        val full = measure(block)
        var first = 0
        while (first < full.lineCount) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val start = full.getLineStart(first)
            if (start >= block.value.length) break
            val bottom = full.getLineTop(first) + available()
            var last = first
            while (last + 1 < full.lineCount && full.getLineBottom(last + 1) <= bottom) last++

            // A new TextView adds its own font padding and a final line after a hard break.
            // Recheck only the candidate page, never the entire remaining chapter.
            var part = block.slice(start, full.getLineEnd(last))
            var size = if (part === block) full.height else measure(part).height
            while (size > available() && last > first) {
                last--
                part = block.slice(start, full.getLineEnd(last))
                size = measure(part).height
            }
            if (size > available() && parts.isNotEmpty()) {
                finish()
                continue
            }
            if (size > box.height) {
                // A single heading can exceed the viewport in split-screen at high font scale.
                var reduced = box.copy(scale = box.height.toFloat() / size)
                while (measure(part, reduced.paint(context, fontSp)).height > box.height && reduced.scale > 0.01f) {
                    reduced = reduced.copy(scale = reduced.scale * 0.9f)
                }
                pages.add(ReadingChapter(listOf(part), reduced))
            } else {
                append(part, size)
                if (start + part.value.length < block.value.length) finish()
            }
            first = last + 1
        }
    }
    finish()
    if (pages.isEmpty()) pages.add(ReadingChapter(emptyList(), box))
    return pages
}
