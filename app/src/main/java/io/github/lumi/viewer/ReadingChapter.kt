package io.github.lumi.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal data class ReadingStyle(val start: Int, val end: Int, val tag: String)

internal sealed interface ReadingBlock {
    data class Text(val value: String, val styles: List<ReadingStyle> = emptyList()) : ReadingBlock
    data class Picture(val bitmap: Bitmap, val alt: String) : ReadingBlock
}

class ReadingChapter internal constructor(internal val blocks: List<ReadingBlock>) {
    fun view(context: Context, fontSp: Int): View {
        val density = context.resources.displayMetrics.density
        val inset = (24 * density).roundToInt()
        val palette = context.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
        val color = try {
            palette.getColorStateList(0)
        } finally {
            palette.recycle()
        }
        val column = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val max = (minOf(720, fontSp * 36) * density).roundToInt() + 2 * inset
                val width = minOf(MeasureSpec.getSize(widthMeasureSpec), max)
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(inset, inset, inset, inset * 2)
        }
        for (block in blocks) {
            val child = when (block) {
                is ReadingBlock.Text -> TextView(context).apply {
                    textSize = fontSp.toFloat()
                    if (color != null) setTextColor(color)
                    setLineSpacing(0f, 1.35f)
                    if (Build.VERSION.SDK_INT >= 29) breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
                    setTextIsSelectable(true)
                    text = block.styledText()
                }
                is ReadingBlock.Picture -> ImageView(context).apply {
                    setImageBitmap(block.bitmap)
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = block.alt.ifBlank { null }
                }
            }
            column.addView(child, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (column.childCount > 0) topMargin = (16 * density).roundToInt()
            })
        }
        return FrameLayout(context).apply {
            addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
    }

    private fun ReadingBlock.Text.styledText(): CharSequence {
        if (styles.isEmpty()) return value
        return SpannableString(value).apply {
            for ((start, end, tag) in styles) {
                val style = if (tag == "i" || tag == "em") Typeface.ITALIC else Typeface.BOLD
                setSpan(StyleSpan(style), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (tag.startsWith("h")) {
                    val size = if (tag == "h1") 1.5f else 1.25f
                    setSpan(RelativeSizeSpan(size), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
    }
}
