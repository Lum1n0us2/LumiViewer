package io.github.lumi.viewer

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import java.util.concurrent.Future

// The public entry point only accepts provider URIs. Local paths stay inside this app.
class ExternalReaderActivity : ReaderActivity() {
    override val documentUri get() = intent.data?.takeIf { it.scheme == "content" }
}

open class ReaderActivity : LumiActivity() {
    protected open val documentUri get() = intent.data
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var request: Future<*>? = null
    private var generation = 0
    private val history by lazy { History(this) }
    private lateinit var document: Document
    private lateinit var header: LinearLayout
    private lateinit var footer: LinearLayout
    private lateinit var body: FrameLayout
    private lateinit var filename: TextView
    private lateinit var smaller: View
    private lateinit var larger: View
    private lateinit var previous: View
    private lateinit var next: View
    private lateinit var position: TextView
    private lateinit var slider: SeekBar
    private var index = 0
    private var font = 18
    private var showing = false
    private var scroll: ScrollView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = documentUri ?: return finish()
        document = Document(applicationContext, uri)
        font = settings.getInt("font", 18)
        val layout = column()
        header = row().apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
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
        layout.full(header)
        body = FrameLayout(this)
        layout.expand(body)
        footer = row().apply {
            visibility = GONE
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        previous = icon(R.drawable.previous, getString(R.string.previous)) { changePage(index - 1) }
        next = icon(R.drawable.next, getString(R.string.next)) { changePage(index + 1) }
        position = label("", 14).apply { typeface = Typeface.MONOSPACE }
        slider = SeekBar(this).apply {
            contentDescription = getString(R.string.position)
            minimumHeight = dp(48)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var dragging = false
                override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(bar: SeekBar) {
                    dragging = false
                    changePage(bar.progress)
                }
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser && !dragging) changePage(value)
                    showNumber(value)
                }
            })
        }
        footer.addView(previous)
        footer.expand(slider)
        footer.addView(position)
        footer.addView(next)
        layout.full(footer)
        setScreen(layout)
        load({ document.open() }, { recreate() }) {
            filename.text = document.name
            slider.max = document.count - 1
            if (document.reading != null) {
                smaller.visibility = VISIBLE
                larger.visibility = VISIBLE
                updateFontButtons()
            }
            if (document.count > 1) footer.visibility = VISIBLE
            val last = history.list().firstOrNull { it.uri == uri }
            index = (last?.index ?: 0).coerceIn(0, document.count - 1)
            body.post { if (!isDestroyed) render(last?.scroll ?: 0f) }
        }
    }

    private fun fontButton(title: String, description: Int, delta: Int) = label(title, 16, true).apply {
        gravity = Gravity.CENTER
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        visibility = GONE
        contentDescription = getString(description)
        pressable {
            font = (font + delta).coerceIn(12, 36)
            settings.edit().putInt("font", font).apply()
            updateFontButtons()
            render(scrollFraction())
        }
    }

    private fun updateFontButtons() {
        smaller.available(font > 12)
        larger.available(font < 36)
    }

    private fun View.available(enabled: Boolean) {
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.35f
    }

    private fun changePage(page: Int) {
        if (page == index || page !in 0 until document.count) return
        index = page
        render()
    }

    private fun showNumber(page: Int) {
        position.text = getString(R.string.page_number, page + 1, document.count)
    }

    private fun render(fraction: Float = 0f) {
        val page = index
        previous.available(page > 0)
        next.available(page + 1 < document.count)
        slider.progress = page
        showNumber(page)
        scroll = null
        showing = false
        val reading = document.reading
        val retry = { render(fraction) }
        if (reading != null) {
            load({ reading.chapter(page) }, retry) { chapter ->
                val content = ScrollView(this)
                content.addView(chapter.view(this, font), MATCH_PARENT, WRAP_CONTENT)
                scroll = content
                content.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                                 oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                        v.removeOnLayoutChangeListener(this)
                        content.scrollTo(0, (scrollRange(content) * fraction).toInt())
                    }
                })
                display(content, fraction)
            }
        } else {
            val width = body.width.coerceAtLeast(320)
            val height = body.height.coerceAtLeast(320)
            load({ document.media!!.render(page, width, height) }, retry) { drawable ->
                val image = ZoomView(this).apply {
                    contentDescription = document.name
                    onPage = { changePage(index + it) }
                    onToggle = {
                        val hide = header.visibility == VISIBLE
                        header.visibility = if (hide) GONE else VISIBLE
                        footer.visibility = if (hide || document.count == 1) GONE else VISIBLE
                    }
                    setImageDrawable(drawable)
                }
                display(image, 0f)
            }
        }
    }

    private fun display(content: View, fraction: Float) {
        body.removeAllViews()
        body.addView(content, MATCH_PARENT, MATCH_PARENT)
        showing = true
        if (document.uri.scheme == "content" && !android.provider.DocumentsContract.isTreeUri(document.uri)) {
            try {
                contentResolver.takePersistableUriPermission(document.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // ACTION_VIEW may grant access for this session only.
            }
        }
        remember(fraction)
    }

    private fun scrollRange(view: ScrollView) = (view.getChildAt(0).height - view.height).coerceAtLeast(0)
    private fun scrollFraction(): Float {
        val view = scroll ?: return 0f
        return (view.scrollY.toFloat() / scrollRange(view).coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    private fun remember(fraction: Float) {
        history.remember(Recent(document.uri, document.name, document.format, index, document.count, fraction))
    }

    private fun <T> load(task: () -> T, retry: () -> Unit, done: (T) -> Unit) {
        val token = ++generation
        request?.cancel(false)
        body.removeAllViews()
        body.addView(label(getString(R.string.loading)).apply {
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.muted))
            visibility = View.INVISIBLE
            postDelayed({ visibility = VISIBLE }, 250)
        }, MATCH_PARENT, MATCH_PARENT)
        request = worker.submit {
            val result = runCatching(task)
            main.post {
                if (!isDestroyed && !isFinishing && generation == token) {
                    result.fold(done) { error -> showError(error, retry) }
                }
            }
        }
    }

    private fun showError(error: Throwable, retry: () -> Unit) {
        header.visibility = VISIBLE
        if (slider.max > 0 && filename.text.isNotEmpty()) footer.visibility = VISIBLE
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
        body.removeAllViews()
        body.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(panel)
        })
    }

    override fun onPause() {
        if (showing) remember(scrollFraction())
        super.onPause()
    }

    override fun onDestroy() {
        request?.cancel(true)
        main.removeCallbacksAndMessages(null)
        if (::document.isInitialized) worker.execute { document.close() }
        worker.shutdown()
        super.onDestroy()
    }
}
