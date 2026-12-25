package io.github.lumi.viewer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextClock
import android.widget.TextView
import kotlin.math.roundToInt

// Each chapter is measured independently. Do not decode other chapters just to
// calculate a percentage. A partially visible last screen counts as one page.
internal data class StatusPosition(val first: Int, val last: Int, val count: Int, val percent: Int) {
    val label get() = if (first == last) "$first/$count" else "$first–$last/$count"

    companion object {
        fun pages(index: Int, columns: Int, count: Int, chapter: Int = 0, chapters: Int = 1): StatusPosition {
            val start = spreadStart(index, columns)
            val end = minOf(start + columns, count)
            return StatusPosition(start + 1, end, count, percentage(chapter, chapters, end.toDouble() / count))
        }

        fun scroll(y: Int, range: Int, height: Int, chapter: Int, chapters: Int): StatusPosition {
            val offset = y.coerceIn(0, range)
            val count = if (range == 0) 1 else 2 + (range - 1) / height
            val page = if (offset == range) count else 1 + offset / height
            val fraction = if (range == 0) 1.0 else offset.toDouble() / range
            return StatusPosition(page, page, count, percentage(chapter, chapters, fraction))
        }

        private fun percentage(chapter: Int, chapters: Int, fraction: Double): Int {
            if (chapter == chapters - 1 && fraction == 1.0) return 100
            return ((chapter + fraction) * 100 / chapters).roundToInt().coerceIn(0, 99)
        }
    }
}

internal class ReaderStatusBar(context: Context, private val mode: StatusMode) : LinearLayout(context) {
    constructor(context: Context) : this(context, StatusMode.CLOCK_FILE_PAGE)

    // Reserve the same line box before and after the first page is measured.
    // Fallback fonts for chapter labels or filenames can otherwise move the last line.
    private val fontPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
    val rowHeight = maxOf(context.dp(22), (fontPx * 1.55f).roundToInt() + context.dp(4))
    private val ink = context.getColor(R.color.ink)
    private val title = if (mode.filename) field() else null
    private val middle = title ?: Space(context)
    private val counter = if (mode.pages || mode.progress) field().apply { setTextColor(context.getColor(R.color.link)) } else null
    private var previous: StatusPosition? = null
    private var cutouts = emptyList<Rect>()
    private var free = emptyArray<Rect>()
    private val location = IntArray(2)

    init {
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        isBaselineAligned = false
        setPadding(context.dp(12), context.dp(2), context.dp(12), context.dp(2))
        setBackgroundColor(context.getColor(R.color.paper))
        if (mode.clock) {
            addView(BatteryGauge(context), context.dp(19), context.dp(10))
            addView(TextClock(context).apply {
                format12Hour = "a hh:mm"
                format24Hour = "HH:mm"
                setTextColor(ink)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, fontPx)
                includeFontPadding = false
                setSingleLine()
                setPadding(context.dp(5), 0, context.dp(10), 0)
            })
        }
        expand(middle)
        counter?.let {
            it.setPadding(context.dp(8), 0, 0, 0)
            addView(it)
        }
    }

    internal fun avoidCutout(bounds: List<Rect>) {
        val sorted = bounds.filterNot { it.isEmpty }.sortedBy { it.left }
        if (cutouts == sorted) return
        cutouts = sorted.map { Rect(it) }
        free = Array(cutouts.size + 1) { Rect() }
        requestLayout()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (cutouts.isEmpty()) return

        // The window can move or resize between inset delivery and layout.
        getLocationOnScreen(location)
        val gap = context.dp(4)
        var start = paddingLeft
        val end = maxOf(start, width - paddingRight)
        for (i in cutouts.indices) {
            val hole = cutouts[i]
            if (hole.bottom <= location[1] || hole.top >= location[1] + height) {
                free[i].setEmpty()
                continue
            }
            val before = (hole.left - location[0] - gap).coerceIn(start, end)
            free[i].set(start, 0, before, height)
            start = (hole.right - location[0] + gap).coerceIn(start, end)
        }
        free.last().set(start, 0, end, height)
        fun widest() = free.maxBy { it.width() }

        // Keep the clock and battery together. Give the filename the longest
        // continuous space remaining so its ellipsis never falls under a camera.
        if (mode.clock) {
            val battery = getChildAt(0)
            val clock = getChildAt(1)
            val slot = free.firstOrNull { it.width() >= battery.width + clock.width } ?: widest()
            battery.fitBetween(slot.left, minOf(slot.left + battery.width, slot.right))
            clock.fitBetween(battery.right, minOf(battery.right + clock.width, slot.right))
            slot.left = clock.right
        }
        counter?.let {
            val slot = free.lastOrNull { area -> area.width() >= it.width } ?: widest()
            it.fitBetween(maxOf(slot.left, slot.right - it.width), slot.right)
            slot.right = it.left
        }
        val slot = widest()
        middle.fitBetween(slot.left, slot.right)
    }

    private fun View.fitBetween(start: Int, end: Int) {
        if (width != end - start) {
            measure(MeasureSpec.makeMeasureSpec(end - start, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
        layout(start, top, end, bottom)
    }

    private fun field() = TextView(context).apply {
        setTextColor(ink)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, fontPx)
        includeFontPadding = false
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }

    fun showFile(name: CharSequence) {
        title?.text = name
        previous = null
        counter?.text = ""
    }

    fun showPosition(position: StatusPosition, chapter: Int = 0, chapters: Int = 1) {
        if (counter == null || position == previous) return
        previous = position
        counter.text = buildString {
            if (mode.pages) {
                if (chapters > 1) append(context.getString(R.string.status_chapter_page, chapter + 1, chapters, position.label))
                else append(position.label)
            }
            if (mode.progress) {
                if (isNotEmpty()) append("  ")
                append(position.percent).append('%')
            }
        }
    }
}

private class BatteryGauge(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.link) }
    private var percent = -1
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            percent = if (scale > 0 && level in 0..scale) (level * 100f / scale).roundToInt() else -1
            contentDescription = if (percent < 0) context.getString(R.string.battery_unknown)
                else context.getString(R.string.battery_remaining, percent)
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    override fun onDetachedFromWindow() {
        context.unregisterReceiver(receiver)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val unit = width / 19f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = unit
        canvas.drawRect(2.5f * unit, unit, width - unit * .5f, height - unit, paint)
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, height * .32f, 2 * unit, height * .68f, paint)
        val cells = (percent.coerceAtLeast(0) + 24) / 25
        for (cell in 0 until cells) {
            val end = width - (2 + cell * 3.5f) * unit
            canvas.drawRect(end - 2.5f * unit, 2.5f * unit, end, height - 2.5f * unit, paint)
        }
    }
}
