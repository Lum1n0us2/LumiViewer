package io.github.lumi.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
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
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import java.nio.ByteBuffer
import java.util.Date
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private val LibraryEntry.hasCover get() = isFolder || format == "zip"

internal class BrowserAdapter(private val context: Context, private val library: Library) : BaseAdapter() {
    private var entries = emptyList<LibraryEntry>()
    private var parents = emptyMap<Uri, List<LibraryEntry>>()
    private var grid = false
    private var roots = false
    private val dateFormat = DateFormat.getDateFormat(context)
    private val edge = context.dp(108).coerceIn(108, 256)
    private val main = Handler(Looper.getMainLooper())
    private val workers = ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS, ArrayBlockingQueue(128))
        .apply { allowCoreThreadTimeOut(true) }
    private val pending = mutableMapOf<Cell, Preview>()
    private class Cached(val bitmap: Bitmap?)
    private val cache = object : LruCache<LibraryEntry, Cached>(6 * 1024 * 1024) {
        // Bound cached misses for empty folders and ZIPs as well as bitmap memory.
        override fun sizeOf(key: LibraryEntry, value: Cached) =
            maxOf(4096, value.bitmap?.allocationByteCount ?: 0)
    }

    fun submit(
        entries: List<LibraryEntry>, grid: Boolean, roots: Boolean,
        parents: Map<Uri, List<LibraryEntry>> = emptyMap()
    ) {
        cancelPreviews()
        this.entries = entries
        this.parents = parents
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
        if (grid && !entry.isFolder) {
            cell.detail.text = ""
            // Folders sort first. GridView uses the last cell to position the
            // next row, so only a mixed row needs room for a folder's date.
            val columns = ((parent as? GridView)?.numColumns ?: 1).coerceAtLeast(1)
            val first = position - position % columns
            cell.detail.visibility = if (entries[first].isFolder) View.INVISIBLE else View.GONE
        } else {
            val path = parents[entry.uri]
            cell.detail.ellipsize = if (path == null) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE
            cell.detail.text = when {
                path == null -> describe(entry)
                path.isEmpty() -> context.getString(R.string.locations)
                else -> path.joinToString(" / ") { it.name }
            }
            cell.detail.visibility = View.VISIBLE
        }
        if (pending[cell]?.entry == entry) return cell
        pending.remove(cell)?.let {
            workers.remove(it)
            it.signal.cancel()
        }
        val cached = cache.get(entry)
        cell.showIcon(entry, cached?.bitmap)
        val previewable = when {
            entry.isFolder -> !entry.name.startsWith('.')
            entry.format == "zip" -> entry.size != 0L
            else -> entry.format in imageExtensions
        }
        if (previewable && cached == null && !workers.isShutdown) {
            val job = Preview(entry, cell)
            pending[cell] = job
            try {
                workers.execute(job)
            } catch (_: RejectedExecutionException) {
                pending.remove(cell)
            }
        }
        return cell
    }

    private fun describe(entry: LibraryEntry): String {
        if (roots) return context.getString(R.string.locations)
        val date = entry.modified?.takeIf { it > 0 }?.let { dateFormat.format(Date(it)) }
        if (entry.isFolder) return date ?: "폴더"
        val type = entry.format?.uppercase() ?: "파일"
        val size = entry.size?.takeIf { it >= 0 }?.let { Formatter.formatShortFileSize(context, it) }
        return listOfNotNull(type, size, date).joinToString(" · ")
    }

    private inner class Preview(val entry: LibraryEntry, val cell: Cell) : Runnable {
        val signal = CancellationSignal()

        override fun run() {
            val bitmap = try {
                when {
                    entry.isFolder -> folderCover(entry, signal)
                    entry.format == "zip" -> Document(context, entry.uri).use { document ->
                        document.zipCover(signal) { data ->
                            decodeThumbnail(ImageDecoder.createSource(ByteBuffer.wrap(data)), signal, cover = true)
                        }
                    }
                    else -> thumbnail(entry, signal)
                }
            } catch (_: Exception) {
                null
            }
            if (signal.isCanceled) return
            main.post {
                if (pending[cell] !== this) return@post
                pending.remove(cell)
                if (bitmap != null || entry.hasCover) cache.put(entry, Cached(bitmap))
                if (bitmap != null) cell.showIcon(entry, bitmap)
            }
        }
    }

    private fun folderCover(folder: LibraryEntry, signal: CancellationSignal): Bitmap? {
        val images = if (folder.uri.scheme == "lumi") {
            SharedStorage.coverImages(context, folder.uri, signal)
        } else {
            library.coverImages(folder.uri, signal)
        }
        for (image in images) {
            signal.throwIfCanceled()
            try {
                thumbnail(image, signal, cover = true)?.let { return it }
            } catch (_: Exception) {
                signal.throwIfCanceled()
                // The first image may be damaged or have disappeared during the scan.
            }
        }
        return null
    }

    private fun thumbnail(entry: LibraryEntry, signal: CancellationSignal, cover: Boolean = false): Bitmap? {
        signal.throwIfCanceled()
        val resolver = context.contentResolver
        val local = entry.uri.scheme == "lumi"
        if (!local && Build.VERSION.SDK_INT >= 29) {
            try {
                val bitmap = resolver.loadThumbnail(entry.uri, Size(edge, edge), signal)
                val target = previewSize(bitmap.width, bitmap.height, cover) ?: return bitmap
                return Bitmap.createScaledBitmap(bitmap, target.width, target.height, true)
            } catch (_: java.io.IOException) {
                // Some document providers can open an image but offer no thumbnail.
            }
        }
        signal.throwIfCanceled()
        if (entry.size == null || entry.size !in 1L..16L * 1024 * 1024) return null
        val source = if (local) ImageDecoder.createSource(SharedStorage.file(context, entry.uri))
            else ImageDecoder.createSource(resolver, entry.uri)
        return decodeThumbnail(source, signal, cover)
    }

    private fun decodeThumbnail(source: ImageDecoder.Source, signal: CancellationSignal, cover: Boolean): Bitmap {
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            signal.throwIfCanceled()
            val w = info.size.width
            val h = info.size.height
            require(w.toLong() * h <= 40_000_000)
            previewSize(w, h, cover)?.let { decoder.setTargetSize(it.width, it.height) }
        }
    }

    private fun previewSize(width: Int, height: Int, cover: Boolean): Size? {
        // Covers fill the tile. Keep the shorter side sharp but cap panoramic images at twice the edge.
        val longest = maxOf(width, height)
        val reference = if (cover) maxOf(minOf(width, height), (longest + 1) / 2) else longest
        if (reference <= edge) return null
        fun scaled(side: Int) = (side.toLong() * edge / reference).toInt().coerceAtLeast(1)
        return Size(scaled(width), scaled(height))
    }

    private fun cancelPreviews() {
        workers.queue.clear()
        pending.values.forEach { it.signal.cancel() }
        pending.clear()
        main.removeCallbacksAndMessages(null)
    }

    fun clearPreviews() {
        cancelPreviews()
        cache.evictAll()
    }

    fun close() {
        clearPreviews()
        workers.shutdownNow()
    }

    private class Cell(context: Context, val grid: Boolean) : LinearLayout(context) {
        private val icon = ImageView(context)
        private val coverMark = ImageView(context).apply {
            setBackgroundColor(context.getColor(R.color.paper))
            val inset = context.dp(1)
            setPadding(inset, inset, inset, inset)
            visibility = INVISIBLE
        }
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
            val edge = context.dp(if (grid) 96 else 48)
            val mark = context.dp(if (grid) 24 else 18)
            addView(FrameLayout(context).apply {
                addView(icon, MATCH_PARENT, MATCH_PARENT)
                addView(coverMark, FrameLayout.LayoutParams(mark, mark, Gravity.BOTTOM or Gravity.START))
            }, if (grid) MATCH_PARENT else edge, edge)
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

        fun showIcon(entry: LibraryEntry, bitmap: Bitmap?) {
            val cover = entry.hasCover && bitmap != null
            coverMark.visibility = if (cover) VISIBLE else INVISIBLE
            if (cover) {
                coverMark.setImageResource(if (entry.isFolder) R.drawable.browser_folder else R.drawable.browser_zip)
            }
            icon.contentDescription = if (entry.isFolder) context.getString(R.string.folders) else null
            icon.scaleType = when {
                cover -> ImageView.ScaleType.CENTER_CROP
                bitmap != null -> ImageView.ScaleType.FIT_CENTER
                else -> ImageView.ScaleType.CENTER_INSIDE
            }
            if (bitmap != null) {
                icon.setImageBitmap(bitmap)
            } else {
                icon.setImageResource(when {
                    entry.isFolder -> R.drawable.browser_folder
                    entry.format == "epub" -> R.drawable.book
                    entry.format == "zip" -> R.drawable.browser_zip
                    entry.format == "pdf" -> R.drawable.browser_pdf
                    entry.format in imageExtensions -> R.drawable.browser_image
                    else -> R.drawable.browser_file
                })
            }
        }
    }
}
