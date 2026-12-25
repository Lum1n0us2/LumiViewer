package io.github.lumi.viewer

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.roundToInt
import kotlin.random.Random

// The public entry point only accepts provider URIs. Local paths stay inside this app.
class ExternalReaderActivity : ReaderActivity() {
    override val documentUri get() = intent.data?.takeIf { it.scheme == "content" }
    override val imageFolder: Uri? get() = null
}

open class ReaderActivity : LumiActivity() {
    internal override val readerWindow get() = true
    protected open val documentUri get() = intent.data
    protected open val imageFolder by lazy { intent.getStringExtra(IMAGE_FOLDER)?.let(Uri::parse) }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var request: Future<*>? = null
    private var generation = 0
    private val history by lazy { History(this) }
    private lateinit var document: Document
    private lateinit var header: LinearLayout
    private lateinit var footer: LinearLayout
    private lateinit var body: PaperSurface
    private var status: ReaderStatusBar? = null
    private lateinit var filename: TextView
    private lateinit var configure: View
    private lateinit var bookmarkButton: ImageButton
    private lateinit var bookmarks: Bookmarks
    private var savedMarks = emptyList<Bookmark>()
    private var markedScrollPositions = emptySet<Int>()
    private var bookmarkList: AlertDialog? = null
    private lateinit var smaller: View
    private lateinit var larger: View
    private lateinit var previous: View
    private lateinit var next: View
    private lateinit var position: TextView
    private lateinit var slider: SeekBar
    private var index = 0
    private lateinit var options: ViewerOptions
    private var pages = emptyList<ReadingChapter>()
    private var pageIndex = 0
    private var spread = 1
    private var textColumns = 1
    private val paged get() = options.paged && document.reading != null
    private val seekInChapter get() = paged && document.count == 1
    private var opened = false
    private var controlsVisible = false
    private var showing = false
    private var loading = false
    private var pendingFraction = 0f
    private var triedPersistingAccess = false
    private var scroll: ScrollView? = null
    private var shuffleSeed = Random.nextLong()
    private var sessionOrder: ImageOrder? = null
    private var waitingForOrder = false
    private var orderDialog: AlertDialog? = null
    private var resumed = false
    private val activeOrder get() = sessionOrder ?: options.imageOrder
    private val shuffled get() = document.media != null && activeOrder == ImageOrder.RANDOM

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        options = viewerOptions()
        if (options.imageOrder == ImageOrder.ASK) {
            val saved = savedInstanceState?.getString("sessionOrder")
            sessionOrder = ImageOrder.entries.firstOrNull { it.name == saved && it != ImageOrder.ASK }
        }
        val resumingShuffle = activeOrder == ImageOrder.RANDOM &&
            savedInstanceState?.containsKey("shuffleSeed") == true
        if (resumingShuffle) shuffleSeed = checkNotNull(savedInstanceState).getLong("shuffleSeed")
        val image = if (imageFolder == null) null else
            savedInstanceState?.getString(if (resumingShuffle) "shuffleAnchor" else "image")
        val uri = image?.let(Uri::parse) ?: documentUri ?: return finish()
        document = Document(applicationContext, uri)
        controlsVisible = savedInstanceState?.getBoolean("controlsVisible") ?: false
        header = row()
        header.addView(icon(R.drawable.back, getString(R.string.back)) { finish() })
        filename = label("", 16, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(dp(4), 0, dp(4), 0)
        }
        header.expand(filename)
        smaller = fontButton("가−", R.string.smaller, -2)
        larger = fontButton("가+", R.string.larger, 2)
        header.addView(smaller)
        header.addView(larger)
        bookmarkButton = icon(R.drawable.bookmark, getString(R.string.bookmarks), ::openBookmarks)
            .apply { visibility = GONE }
        header.addView(bookmarkButton)
        configure = settingsButton { document.media != null }.apply { visibility = GONE }
        header.addView(configure)
        body = PaperSurface(this)
        body.cancelRequest = {
            if (!loading) {
                generation++
                request?.cancel(false)
            }
        }
        footer = row()
        previous = icon(R.drawable.previous, getString(R.string.previous)) { step(-1) }
        next = icon(R.drawable.next, getString(R.string.next)) { step(1) }
        position = label("", 14).apply { typeface = Typeface.MONOSPACE }
        slider = SeekBar(this).apply {
            contentDescription = getString(R.string.position)
            minimumHeight = dp(48)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var dragging = false
                override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(bar: SeekBar) {
                    dragging = false
                    seek(bar.progress)
                }
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (!fromUser || !opened) return
                    if (dragging) showNumber(value) else seek(value)
                }
            })
        }
        footer.addView(previous)
        footer.expand(slider)
        footer.addView(position)
        footer.addView(next)
        // The strip owns its row outside the moving pages. The temporary
        // controls cover it without changing the measured reading area.
        val readingArea = if (options.statusMode == StatusMode.HIDDEN) body else {
            val bar = ReaderStatusBar(this, options.statusMode)
            status = bar
            column().apply {
                addView(bar, MATCH_PARENT, bar.rowHeight)
                expand(body)
            }
        }
        setReaderScreen(readingArea, header, footer, options.screenMode, status)
        setControls(controlsVisible)
        val savedIndex = when {
            resumingShuffle -> savedInstanceState?.getInt("shuffleIndex")
            sessionOrder != null && savedInstanceState?.containsKey("sessionIndex") == true ->
                savedInstanceState.getInt("sessionIndex")
            else -> null
        }
        val zipId = savedInstanceState?.getString("zipId")
        whenUnlocked { openDocument(savedIndex, zipId) }
    }

    private fun openDocument(savedIndex: Int?, zipId: String?) {
        val folder = imageFolder
        val order = activeOrder
        load({
            document.open(folder, order, shuffleSeed)
            // A session order (including shuffle) uses display positions.
            // Re-locate the saved image after decoding and sorting the names.
            if (zipId != null && document.format == "zip")
                document.bookmarkIndex(savedIndex ?: 0, zipId, null) ?: savedIndex
            else savedIndex
        }, { recreate() }) { restoredIndex ->
            if (order == ImageOrder.ASK && document.media != null && document.count > 1) {
                waitingForOrder = true
                body.removeAllViews()
                promptForOrder()
            } else {
                beginReading(restoredIndex)
            }
        }
    }

    private fun lastRead() = history.list().firstOrNull { it.uri == document.uri }

    private fun promptForOrder() {
        if (!waitingForOrder || !resumed || orderDialog != null) return
        whenUnlocked {
            if (!resumed || isFinishing || isDestroyed) return@whenUnlocked
            val resumePage = lastRead()?.let(document::savedSource)?.takeIf { it in 1 until document.count }?.plus(1)
            orderDialog = readingOrderDialog(document.name, document.count, document.format == "pdf", resumePage) { order ->
                waitingForOrder = false
                orderDialog = null
                sessionOrder = order
                // The file is already indexed. Sort the metadata on the worker
                // before decoding a page or creating any history entry.
                load({ document.applyImageOrder(order, shuffleSeed) }, { recreate() }) {
                    beginReading()
                }
            }
        }
    }

    private fun beginReading(savedIndex: Int? = null) {
        opened = true
        val key = if (document.imageGroup) checkNotNull(imageFolder) else document.uri
        bookmarks = Bookmarks(this, key, document.imageGroup)
        savedMarks = bookmarks.list()
        filename.text = document.name
        configure.visibility = VISIBLE
        if (document.reading != null) {
            smaller.visibility = VISIBLE
            larger.visibility = VISIBLE
            updateFontButtons()
        }
        setControls(controlsVisible)
        val resume = !shuffled && (sessionOrder == null || sessionOrder == ImageOrder.ASCENDING)
        val last = if (resume) lastRead() else null
        index = savedIndex?.coerceIn(0, document.count - 1) ?: document.initialIndex(last)
        // Wait for the full reading area, including the display cutout insets.
        body.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                if (v.width <= 0 || v.height <= 0) return
                v.removeOnLayoutChangeListener(this)
                val density = resources.displayMetrics.density
                if (document.media != null)
                    spread = spreadSize(options.wide, v.width, v.height, density, document.count)
                if (paged)
                    textColumns = spreadSize(options.textWide, v.width, v.height, density)
                main.post {
                    if (!isFinishing && !isDestroyed) render(last?.scroll ?: 0f)
                }
            }
        })
        body.requestLayout()
    }

    private fun setControls(visible: Boolean) {
        controlsVisible = visible
        header.visibility = if (visible) VISIBLE else GONE
        if (visible) updateBookmarkButton()
        footer.visibility = if (visible && opened && (document.count > 1 || paged)) VISIBLE else GONE
        status?.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private fun toggleControls() = setControls(!controlsVisible)

    private fun currentMarks(): List<Bookmark> {
        if (!showing) return emptyList()
        scroll?.let { view ->
            if (!view.isLaidOut || view.height == 0) return emptyList()
            val status = StatusPosition.scroll(view.scrollY, scrollRange(view), view.height, index, document.count)
            return listOf(Bookmark(index, anchor = view.scrollAnchor(), leaf = status.first - 1, percent = status.percent))
        }
        if (paged) return (pageIndex until minOf(pageIndex + textColumns, pages.size)).map { leaf ->
            Bookmark(index, anchor = pages.pageAnchor(leaf), leaf = leaf)
        }
        val first = spreadStart(index, spread)
        return (first until minOf(first + spread, document.count)).map { page ->
            Bookmark(document.sourceIndex(page), document.zipId(page), document.imageAt(page)?.uri)
        }
    }

    private fun visibleSlot(mark: Bookmark, visible: List<Bookmark>): Int? {
        if (mark.anchor != null && mark.source == index) {
            if (paged) return (pages.pageFor(mark.anchor) - pageIndex).takeIf { it in visible.indices }
            scroll?.let { return if (it.scrollFor(mark.anchor) == it.scrollY) 0 else null }
        }
        return visible.indexOfFirst(mark::samePosition).takeIf { it >= 0 }
    }

    // Map saved offsets once per layout, never once per scroll event.
    private fun mapScrollMarks() {
        val view = scroll ?: return
        markedScrollPositions = savedMarks.mapNotNullTo(mutableSetOf()) {
            if (it.source == index && it.anchor != null) view.scrollFor(it.anchor) else null
        }
    }

    private fun updateBookmarkButton() {
        if (!controlsVisible) return
        bookmarkButton.visibility = if (showing) VISIBLE else View.INVISIBLE
        if (!showing) return
        val marked = scroll?.let { it.scrollY in markedScrollPositions } ?: run {
            val visible = currentMarks()
            savedMarks.any { visibleSlot(it, visible) != null }
        }
        if (marked != bookmarkButton.isSelected) {
            bookmarkButton.isSelected = marked
            bookmarkButton.setImageResource(if (marked) R.drawable.bookmark_saved else R.drawable.bookmark)
        }
    }

    private fun openBookmarks() {
        if (appLocked || !showing || bookmarkList?.isShowing == true) return
        body.finishTurn()
        val visible = currentMarks()
        if (visible.isEmpty()) return
        fun refresh() {
            savedMarks = bookmarks.list()
            mapScrollMarks()
            updateBookmarkButton()
        }
        fun item(mark: Bookmark): BookmarkItem {
            val target = mark.target(document)
            val slot = visibleSlot(mark, visible)
            val leaf = when {
                mark.anchor == null -> target ?: mark.source
                slot != null -> visible[slot].leaf
                target == index && paged -> pages.pageFor(mark.anchor)
                else -> mark.leaf
            }
            val page = if (mark.anchor != null && document.count > 1)
                getString(R.string.bookmark_chapter, mark.source + 1, leaf + 1)
            else getString(R.string.bookmark_page, leaf + 1)
            val percent = if (slot != null) visible[slot].percent else mark.percent
            val title = if (percent == null) page else getString(R.string.bookmark_scroll, page, percent)
            val detail = when {
                target == null -> getString(R.string.bookmark_missing)
                document.imageGroup || (document.format == "zip" && options.showInnerName) -> pageName(target)
                else -> null
            }
            return BookmarkItem(mark, target, title, detail, slot)
        }
        bookmarkList = bookmarkDialog(visible.map(::item), saved = {
            savedMarks.map(::item).sortedWith(compareBy({ it.target ?: Int.MAX_VALUE },
                { it.mark.anchor?.offset }, { it.mark.anchor?.inset }))
        }, add = { bookmarks.add(it); refresh() }, remove = { bookmarks.remove(it); refresh() }) { entry ->
            index = checkNotNull(entry.target)
            setControls(false)
            render(anchor = entry.mark.anchor)
        }
        bookmarkList?.setOnDismissListener { if (bookmarkList === it) bookmarkList = null }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!::document.isInitialized) return
        if (opened) {
            savedMarks = bookmarks.list()
            mapScrollMarks()
            updateBookmarkButton()
        }
        val updated = viewerOptions()
        val reflow = if (document.reading != null)
            updated.paged != options.paged || updated.font != options.font ||
                (updated.paged && updated.textWide != options.textWide)
        else updated.wide != options.wide || updated.imageOrder != options.imageOrder ||
            updated.imageFit != options.imageFit ||
            (updated.imageEffect == TurnEffect.PAPER && options.imageEffect != TurnEffect.PAPER)
        if (updated.screenMode != options.screenMode || updated.statusMode != options.statusMode ||
            (updated.zipEncoding != options.zipEncoding && (!opened || document.format == "zip")) ||
            (opened && reflow) || (!opened && updated.imageOrder != options.imageOrder)) {
            recreate()
        } else {
            val rename = opened && document.format == "zip" && options.showInnerName != updated.showInnerName
            options = updated
            promptForOrder()
            if (rename) {
                filename.text = displayName(index)
                if (showing) {
                    body.getChildAt(0)?.updateImageNames(spreadStart(index, spread), ::pageName)
                    updateStatus()
                } else status?.showFile(filename.text)
            }
            if (showing) setGestureMode()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("controlsVisible", controlsVisible)
        if (opened && document.format == "zip" && options.zipEncoding != zipEncoding())
            outState.putString("zipId", document.zipId(index))
        sessionOrder?.let { outState.putString("sessionOrder", it.name) }
        if (opened && shuffled) {
            outState.putLong("shuffleSeed", shuffleSeed)
            outState.putInt("shuffleIndex", index)
            if (imageFolder != null) outState.putString("shuffleAnchor", document.uri.toString())
        } else if (opened && sessionOrder != null && document.imageAt(index) == null) {
            // A ZIP or PDF can be rotated before its first page reaches history.
            outState.putInt("sessionIndex", index)
        }
        if (opened) document.imageAt(index)?.let { outState.putString("image", it.uri.toString()) }
        super.onSaveInstanceState(outState)
    }

    private fun fontButton(title: String, description: Int, delta: Int) = label(title, 16, true).apply {
        gravity = Gravity.CENTER
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        visibility = GONE
        contentDescription = getString(description)
        pressable {
            options = options.copy(font = (options.font + delta).coerceIn(12, 36))
            settings.edit().putInt("font", options.font).apply()
            updateFontButtons()
            render(scrollFraction())
        }
    }

    private fun updateFontButtons() {
        smaller.available(options.font > 12)
        larger.available(options.font < 36)
    }

    private fun View.available(enabled: Boolean) {
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.35f
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (appLocked || !opened || options.pageInput != PageInput.VOLUME)
            return super.dispatchKeyEvent(event)
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            KeyEvent.KEYCODE_VOLUME_UP -> -1
            else -> return super.dispatchKeyEvent(event)
        }
        if (showing && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (scroll != null) tapScrollPage(direction) else step(direction)
        }
        return true
    }

    private fun step(direction: Int) {
        body.finishTurn()
        if (!opened || (paged && loading)) return
        val leaf = pageIndex + direction * textColumns
        if (paged && leaf in pages.indices) {
            show(textPage(index, pages, leaf), direction)
            return
        }
        stepDocument(direction, fromEnd = paged && direction < 0)
    }

    private fun stepDocument(direction: Int, fromEnd: Boolean) {
        val target = spreadStart(index, spread) + direction * spread
        if (target !in 0 until document.count) return
        index = target
        render(if (fromEnd) 1f else 0f, direction)
    }

    private fun tapScrollPage(direction: Int) {
        val view = scroll ?: return
        if (loading || !view.isLaidOut) return
        // Leave one line of context so a line cut by the screen edge stays readable.
        val distance = (view.height - dp(options.font * 2)).coerceAtLeast(view.height / 2)
        val target = (view.scrollY + direction * distance).coerceIn(0, scrollRange(view))
        when {
            target == view.scrollY -> stepDocument(direction, fromEnd = direction < 0)
            ValueAnimator.areAnimatorsEnabled() -> view.smoothScrollTo(0, target)
            else -> view.scrollTo(0, target)
        }
    }

    private fun seek(value: Int) {
        body.finishTurn()
        if (seekInChapter) {
            val first = spreadStart(value, textColumns)
            if (first in pages.indices && first != pageIndex)
                show(textPage(index, pages, first), first.compareTo(pageIndex))
            slider.progress = pageIndex
        } else if (value in 0 until document.count && index != value) {
            val direction = spreadStart(value, spread).compareTo(spreadStart(index, spread))
            index = value
            render(direction = direction)
        }
        showNumber(value)
    }

    private fun showNumber(value: Int) {
        val first = spreadStart(value, spread)
        val firstLeaf = if (seekInChapter) spreadStart(value, textColumns) else pageIndex
        val pair = textColumns == 2 && firstLeaf < pages.lastIndex
        position.text = when {
            seekInChapter && pair ->
                getString(R.string.spread_number, firstLeaf + 1, firstLeaf + 2, pages.size)
            seekInChapter -> getString(R.string.page_number, firstLeaf + 1, pages.size.coerceAtLeast(1))
            paged && value == index && pair ->
                getString(R.string.chapter_spread, value + 1, document.count, pageIndex + 1, pageIndex + 2, pages.size)
            paged && value == index && pages.isNotEmpty() ->
                getString(R.string.chapter_page, value + 1, document.count, pageIndex + 1, pages.size)
            spread == 2 && first + 1 < document.count ->
                getString(R.string.spread_number, first + 1, first + 2, document.count)
            else -> getString(R.string.page_number, value + 1, document.count)
        }
    }

    private fun updateControls() {
        val first = spreadStart(index, spread)
        previous.available(first > 0 || pageIndex > 0)
        next.available(first + spread < document.count || pageIndex + textColumns < pages.size)
        slider.contentDescription = getString(if (paged && !seekInChapter) R.string.chapter_seek else R.string.position)
        slider.max = if (seekInChapter) spreadStart(pages.lastIndex, textColumns) else document.count - 1
        slider.isEnabled = slider.max > 0
        slider.progress = if (seekInChapter) pageIndex else index
        showNumber(slider.progress)
    }

    private class ReaderPage(
        val view: View,
        val index: Int,
        val parts: List<ReadingChapter> = emptyList(),
        val leaf: Int = 0,
        val fraction: Float = 0f
    )

    private fun render(fraction: Float = 0f, direction: Int = 0, anchor: TextAnchor? = null) {
        body.finishTurn(false)
        pendingFraction = fraction
        scroll = null
        showing = false
        updateBookmarkButton()
        pages = emptyList()
        pageIndex = 0
        updateControls()
        readPage(index, fraction, direction, anchor = anchor)
    }

    private fun preview(direction: Int, ready: (PagePreview) -> Unit): Boolean {
        if (!showing || loading || effect() != TurnEffect.PAPER) return false
        val target = pageIndex + direction * textColumns
        if (paged && target in pages.indices) {
            val page = textPage(index, pages, target)
            ready(PagePreview(page.view) { show(page, 0) })
            return true
        }
        val adjacent = spreadStart(index, spread) + direction * spread
        if (adjacent !in 0 until document.count) return false
        readPage(adjacent, if (paged && direction < 0) 1f else 0f, direction, ready)
        return true
    }

    private fun pageName(page: Int) = document.pageName(page, options.showInnerName)

    private fun displayName(page: Int): String {
        if (options.showInnerName && document.format == "zip" && spread == 2) {
            val first = spreadStart(page, spread)
            if (first + 1 < document.count) return "${pageName(first)} · ${pageName(first + 1)}"
        }
        return pageName(page)
    }

    // Preview and ordinary navigation share the same decoding and pagination path.
    // Only show() replaces the reader state, so a cancelled drag needs no rollback.
    private fun readPage(page: Int, fraction: Float, direction: Int,
                         preview: ((PagePreview) -> Unit)? = null, anchor: TextAnchor? = null) {
        val width = body.width.coerceAtLeast(1)
        val height = body.height
        val reading = document.reading
        val retry = {
            index = page
            render(fraction, anchor = anchor)
        }
        fun <T> read(task: () -> T, bind: (T) -> ReaderPage) {
            load(task, retry, preview != null, { error ->
                if (preview == null) showError(error, retry)
                else preview(PagePreview(errorPanel(error, retry)) {
                    index = page
                    showing = false
                    pages = emptyList()
                    pageIndex = 0
                    filename.text = displayName(page)
                    updateControls()
                    showError(error, retry)
                })
            }) {
                val result = bind(it)
                if (preview == null) show(result, direction)
                else preview(PagePreview(result.view) { show(result, 0) })
            }
        }
        val font = options.font
        if (reading != null && paged) {
            val columnWidth = width / textColumns
            read({ reading.chapter(page).paginate(this, font, columnWidth, height) }) { parts ->
                val leaf = if (anchor != null) parts.pageFor(anchor)
                    else (fraction.coerceIn(0f, 1f) * parts.lastIndex).roundToInt()
                textPage(page, parts, leaf)
            }
        } else if (reading != null) {
            read({ reading.chapter(page) }) { chapter ->
                val content = ScrollView(this)
                content.addView(chapter.view(this, font), MATCH_PARENT, WRAP_CONTENT)
                content.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                                 oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                        v.removeOnLayoutChangeListener(this)
                        val y = if (anchor != null) content.scrollFor(anchor)
                            else (scrollRange(content) * fraction).roundToInt()
                        content.scrollTo(0, y)
                        if (content === scroll) {
                            mapScrollMarks()
                            if (anchor != null) remember(scrollFraction())
                        }
                        updateScrollStatus(content)
                        updateBookmarkButton()
                    }
                })
                ReaderPage(content, page, fraction = fraction)
            }
        } else {
            val first = spreadStart(page, spread)
            val size = minOf(spread, document.count - first)
            val software = options.imageEffect == TurnEffect.PAPER
            if (preview == null) filename.text = displayName(page)
            read({
                val images = List(size) { offset ->
                    try {
                        Result.success(document.renderImage(first + offset,
                            (width / size).coerceAtLeast(1), height, size, software))
                    } catch (error: Exception) {
                        if (error is InterruptedException) throw error
                        Result.failure(error)
                    }
                }
                // Keep a readable page available even if its facing page is damaged.
                if (images.none { it.isSuccess }) images.first().getOrThrow()
                images
            }) { drawables ->
                val image = spreadView(this, drawables, ::pageName,
                    first, ::step, { errorPanel(it, retry) }, ::toggleControls, fit = options.imageFit)
                ReaderPage(image, page)
            }
        }
    }

    private fun textPage(chapter: Int, parts: List<ReadingChapter>, target: Int): ReaderPage {
        val first = spreadStart(target, textColumns)
        val view = textSpreadView(this, parts, first, textColumns, options.font, ::step)
        return ReaderPage(view, chapter, parts, first, first.toFloat() / parts.lastIndex.coerceAtLeast(1))
    }

    private fun effect() = if (document.reading != null) options.textEffect else options.imageEffect

    private fun setGestureMode() {
        body.pageInput = options.pageInput
        body.reverseTaps = options.reverseTaps
        body.prepare = if (effect() == TurnEffect.PAPER) ::preview else null
        body.onCenterTap = if (document.reading != null) ::toggleControls else null
        body.onScrollPageTap = if (scroll != null) ::tapScrollPage else null
    }

    private fun show(page: ReaderPage, direction: Int) {
        index = page.index
        pages = page.parts
        pageIndex = page.leaf
        pendingFraction = page.fraction
        scroll = page.view as? ScrollView
        filename.text = displayName(index)
        updateControls()
        updateStatus()
        body.showPage(page.view, direction, effect())
        setGestureMode()
        showing = true
        updateBookmarkButton()
        if (!shuffled && !triedPersistingAccess && document.uri.scheme == "content" &&
            !android.provider.DocumentsContract.isTreeUri(document.uri)) {
            triedPersistingAccess = true
            try {
                contentResolver.takePersistableUriPermission(document.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // ACTION_VIEW may grant access for this session only.
            }
        }
        remember(page.fraction)
    }

    private fun updateStatus() {
        scroll?.let { content ->
            content.setOnScrollChangeListener { _, _, _, _, _ ->
                updateScrollStatus(content)
                updateBookmarkButton()
            }
        }
        val bar = status ?: return
        bar.showFile(filename.text)
        if (!options.statusMode.pages && !options.statusMode.progress) return
        val content = scroll
        when {
            content != null -> updateScrollStatus(content)
            paged -> bar.showPosition(
                StatusPosition.pages(pageIndex, textColumns, pages.size, index, document.count), index, document.count)
            else -> bar.showPosition(StatusPosition.pages(index, spread, document.count))
        }
    }

    private fun updateScrollStatus(view: ScrollView) {
        if (view !== scroll || view.height == 0 || (!options.statusMode.pages && !options.statusMode.progress)) return
        status?.showPosition(StatusPosition.scroll(view.scrollY, scrollRange(view), view.height, index, document.count),
            index, document.count)
    }

    private fun scrollRange(view: ScrollView) = (view.getChildAt(0).height - view.height).coerceAtLeast(0)
    private fun scrollFraction(): Float {
        if (pages.isNotEmpty()) return pageIndex.toFloat() / pages.lastIndex.coerceAtLeast(1)
        val view = scroll?.takeIf { it.isLaidOut } ?: return pendingFraction
        return (view.scrollY.toFloat() / scrollRange(view).coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    private fun remember(fraction: Float) {
        if (document.media != null &&
            (shuffled || settings.choice(IMAGE_ORDER, ImageOrder.ASCENDING) == ImageOrder.RANDOM)) return
        val image = document.imageAt(index)
        val record = if (image != null) {
            Recent(image.uri, image.name, checkNotNull(image.format), 0, 1, 0f, imageFolder)
        } else {
            Recent(document.uri, document.name, document.format, document.sourceIndex(index), document.count, fraction,
                zipId = document.zipId(index))
        }
        history.remember(record)
    }

    private fun <T> load(
        task: () -> T, retry: () -> Unit, preview: Boolean = false,
        failed: (Throwable) -> Unit = { showError(it, retry) }, done: (T) -> Unit
    ) {
        val token = ++generation
        loading = !preview
        request?.cancel(false)
        if (body.childCount == 0) {
            body.addView(label(getString(R.string.loading)).apply {
                gravity = Gravity.CENTER
                setTextColor(getColor(R.color.muted))
                visibility = View.INVISIBLE
                postDelayed({ visibility = VISIBLE }, 250)
            }, MATCH_PARENT, MATCH_PARENT)
        }
        request = worker.submit {
            val result = runCatching(task)
            main.post {
                if (!isDestroyed && !isFinishing && generation == token) {
                    loading = false
                    result.fold(done, failed)
                }
            }
        }
    }

    private fun showError(error: Throwable, retry: () -> Unit) {
        status?.showFile(filename.text)
        setControls(true)
        body.onCenterTap = null
        body.onScrollPageTap = null
        body.showPage(errorPanel(error, retry), 0, TurnEffect.NONE)
    }

    private fun errorPanel(error: Throwable, retry: () -> Unit): View {
        val message = when (error) {
            is OpenError -> getString(error.messageId)
            is SecurityException, is FileNotFoundException -> getString(R.string.no_access)
            else -> error.message?.takeIf { it.any { c -> c in '가'..'힣' } }
                ?: getString(R.string.unreadable)
        }
        val panel = column().apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            full(label(message).apply { gravity = Gravity.CENTER })
            full(action(R.string.retry, retry), 24)
        }
        return ScrollView(this).apply {
            isFillViewport = true
            addView(panel)
        }
    }

    override fun onPause() {
        resumed = false
        if (::body.isInitialized) body.finishTurn()
        if (showing) remember(scrollFraction())
        super.onPause()
    }

    override fun onStop() {
        bookmarkList?.dismiss()
        bookmarkList = null
        orderDialog?.dismiss()
        orderDialog = null
        super.onStop()
    }

    override fun onDestroy() {
        request?.cancel(true)
        main.removeCallbacksAndMessages(null)
        if (::document.isInitialized) worker.execute { document.close() }
        worker.shutdown()
        super.onDestroy()
    }
}
