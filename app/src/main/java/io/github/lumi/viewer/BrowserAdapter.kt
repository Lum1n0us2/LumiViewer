package io.github.lumi.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.Date
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class BrowserAdapter(private val context: Context) : BaseAdapter() {
    private var entries = emptyList<LibraryEntry>()
    private var grid = false
    private var roots = false
    private val dateFormat = DateFormat.getDateFormat(context)
    private val edge = context.dp(56).coerceIn(64, 224)
    private val main = Handler(Looper.getMainLooper())
    private val workers = ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS, ArrayBlockingQueue(128))
        .apply { allowCoreThreadTimeOut(true) }
    private val pending = mutableMapOf<ImageView, Preview>()
    private val cache = object : LruCache<LibraryEntry, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: LibraryEntry, value: Bitmap) = value.allocationByteCount
    }

    fun submit(entries: List<LibraryEntry>, grid: Boolean, roots: Boolean) {
        cancelPreviews()
        this.entries = entries
        this.grid = grid
        this.roots = roots
        notifyDataSetChanged()
    }

    override fun getCount() = entries.size
    override fun getItem(position: Int) = entries[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val cell = (convertView as? Cell)?.takeIf { it.grid == grid } ?: Cell(context, grid)
        val entry = getItem(position)
        cell.title.text = entry.name
        cell.detail.text = describe(entry)
        val icon = cell.icon
        pending.remove(icon)?.let {
            workers.remove(it)
            it.signal.cancel()
        }
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        when {
            entry.isFolder -> icon.setImageResource(R.drawable.browser_folder)
            entry.format == "epub" -> icon.setImageResource(R.drawable.book)
            entry.format == "zip" -> icon.setImageResource(R.drawable.browser_zip)
            entry.format == "pdf" -> icon.setImageResource(R.drawable.browser_pdf)
            entry.format in imageFormats -> {
                icon.setImageResource(R.drawable.browser_image)
                val bitmap = cache.get(entry)
                if (bitmap != null) {
                    icon.setImageBitmap(bitmap)
                } else if (!workers.isShutdown) {
                    val job = Preview(entry, icon)
                    pending[icon] = job
                    try {
                        workers.execute(job)
                    } catch (_: RejectedExecutionException) {
                        pending.remove(icon)
                    }
                }
            }
            else -> icon.setImageResource(R.drawable.browser_file)
        }
        return cell
    }

    private fun describe(entry: LibraryEntry): String {
        if (roots) return "연결한 폴더"
        val date = entry.modified?.takeIf { it > 0 }?.let { dateFormat.format(Date(it)) }
        if (entry.isFolder) return date ?: "폴더"
        val type = entry.format?.uppercase() ?: "파일"
        val size = entry.size?.takeIf { it >= 0 }?.let { Formatter.formatShortFileSize(context, it) }
        return listOfNotNull(type, size, date.takeUnless { grid }).joinToString(" · ")
    }

    private inner class Preview(val entry: LibraryEntry, val icon: ImageView) : Runnable {
        val signal = CancellationSignal()

        override fun run() {
            val bitmap = try {
                thumbnail(entry, signal)
            } catch (_: Exception) {
                null
            }
            main.post {
                if (pending[icon] !== this) return@post
                pending.remove(icon)
                if (bitmap != null) {
                    cache.put(entry, bitmap)
                    icon.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun thumbnail(entry: LibraryEntry, signal: CancellationSignal): Bitmap? {
        val resolver = context.contentResolver
        val local = entry.uri.scheme == "lumi"
        if (!local && Build.VERSION.SDK_INT >= 29) {
            try {
                val bitmap = resolver.loadThumbnail(entry.uri, Size(edge, edge), signal)
                val longest = maxOf(bitmap.width, bitmap.height)
                if (longest <= edge) return bitmap
                return Bitmap.createScaledBitmap(
                    bitmap, scaled(bitmap.width, longest), scaled(bitmap.height, longest), true
                )
            } catch (_: java.io.IOException) {
                // Some document providers can open an image but offer no thumbnail.
            }
        }
        signal.throwIfCanceled()
        if (entry.size == null || entry.size !in 1L..16L * 1024 * 1024) return null
        val source = if (local) ImageDecoder.createSource(SharedStorage.file(context, entry.uri))
            else ImageDecoder.createSource(resolver, entry.uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            signal.throwIfCanceled()
            val w = info.size.width
            val h = info.size.height
            require(w.toLong() * h <= 40_000_000)
            val longest = maxOf(w, h)
            if (longest > edge) {
                decoder.setTargetSize(scaled(w, longest), scaled(h, longest))
            }
        }
    }

    private fun scaled(side: Int, longest: Int) = (side.toLong() * edge / longest).toInt().coerceAtLeast(1)

    private fun cancelPreviews() {
        workers.queue.clear()
        pending.values.forEach { it.signal.cancel() }
        pending.clear()
        main.removeCallbacksAndMessages(null)
    }

    fun close() {
        cancelPreviews()
        workers.shutdownNow()
        cache.evictAll()
    }

    private class Cell(context: Context, val grid: Boolean) : LinearLayout(context) {
        val icon = ImageView(context)
        val title = context.label("", if (grid) 14 else 16).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            if (grid) gravity = Gravity.CENTER
        }
        val detail = context.label("", if (grid) 12 else 13).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(context.getColor(R.color.muted))
            if (grid) gravity = Gravity.CENTER
        }

        init {
            orientation = if (grid) VERTICAL else HORIZONTAL
            gravity = if (grid) Gravity.CENTER else Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(if (grid) 112 else 72)
            val side = context.dp(if (grid) 4 else 8)
            setPadding(side, context.dp(8), side, context.dp(8))
            val edge = context.dp(if (grid) 52 else 44)
            addView(icon, edge, edge)
            val text = context.column().apply {
                full(title, if (grid) 4 else 0)
                full(detail, if (grid) 0 else 3)
            }
            if (grid) addView(text, MATCH_PARENT, WRAP_CONTENT)
            else {
                text.setPaddingRelative(context.dp(16), 0, 0, 0)
                expand(text)
            }
        }
    }

    private companion object {
        val imageFormats = setOf("jpg", "jpeg", "png", "webp", "gif")
    }
}
