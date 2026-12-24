package io.github.lumi.viewer

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONArray
import java.util.concurrent.Executors
import java.util.concurrent.Future

class BrowserActivity : LumiActivity() {
    private val library by lazy { Library(applicationContext) }
    private val files by lazy { BrowserAdapter(this) }
    private val path = mutableListOf<LibraryEntry>()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var job: Future<*>? = null
    private var generation = 0
    private var entries = emptyList<LibraryEntry>()
    private var grid = false
    private var newest = false
    private var ready = false

    private lateinit var listing: GridView
    private lateinit var info: ScrollView
    private lateinit var searchBar: LinearLayout
    private lateinit var search: EditText
    private lateinit var toolbar: LinearLayout
    private lateinit var crumbs: HorizontalScrollView
    private lateinit var options: LinearLayout
    private lateinit var layoutButton: ImageButton
    private lateinit var searchButton: ImageButton
    private lateinit var connectButton: ImageButton
    private lateinit var sortButton: TextView
    private lateinit var hint: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        grid = settings.getBoolean("browserGrid", false)
        newest = settings.getBoolean("browserNewest", false)
        val root = column()
        toolbar = row().apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        toolbar.addView(icon(R.drawable.back, getString(R.string.back), ::back))
        toolbar.expand(label(getString(R.string.browser), 23, true).apply { isAccessibilityHeading = true })
        searchButton = icon(R.drawable.search, getString(R.string.search)) { searching(true) }
        layoutButton = icon(R.drawable.grid, getString(R.string.grid_view)) {
            grid = !grid
            settings.edit().putBoolean("browserGrid", grid).apply()
            showEntries(listing.firstVisiblePosition)
        }
        connectButton = icon(R.drawable.connect, getString(R.string.connect), ::connect)
        toolbar.addView(searchButton)
        toolbar.addView(layoutButton)
        toolbar.addView(connectButton)
        root.full(toolbar)

        searchBar = row().apply {
            visibility = GONE
            setPadding(dp(16), dp(4), dp(4), dp(4))
        }
        search = EditText(this).apply {
            hint = getString(R.string.search_hint)
            setTextColor(getColor(R.color.ink))
            setHintTextColor(getColor(R.color.muted))
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { if (ready) showEntries() }
            })
        }
        searchBar.expand(search)
        searchBar.addView(icon(R.drawable.close, getString(R.string.search_close)) { searching(false) })
        root.full(searchBar)
        root.line()
        options = row().apply { setPadding(dp(8), 0, dp(4), 0) }
        crumbs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        options.expand(crumbs)
        sortButton = label("", 14, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            minimumWidth = dp(64)
            setTextColor(getColor(R.color.link))
            pressable {
                newest = !newest
                settings.edit().putBoolean("browserNewest", newest).apply()
                showEntries()
            }
        }
        options.addView(sortButton)
        options.addView(icon(R.drawable.refresh, getString(R.string.refresh)) { reload() })
        root.full(options)
        listing = GridView(this).apply {
            adapter = files
            setPadding(dp(8), 0, dp(8), dp(8))
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = ColorDrawable(if (dark) 0x3383b6ff else 0x190066ff)
            setOnItemClickListener { _, _, position, _ ->
                val entry = files.getItem(position)
                if (entry.isFolder) {
                    path.add(entry)
                    reload()
                } else {
                    startActivity(Intent(this@BrowserActivity, ReaderActivity::class.java).setData(entry.uri))
                }
            }
            setOnItemLongClickListener { _, _, position, _ ->
                if (path.isNotEmpty()) return@setOnItemLongClickListener false
                confirmDisconnect(files.getItem(position))
                true
            }
        }
        info = ScrollView(this).apply { isFillViewport = true }
        root.expand(FrameLayout(this).apply {
            addView(listing, MATCH_PARENT, MATCH_PARENT)
            addView(info, MATCH_PARENT, MATCH_PARENT)
        })
        hint = label(getString(R.string.disconnect_hint), 13).apply {
            setTextColor(getColor(R.color.muted))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        root.full(hint)
        setScreen(root)
        restorePath()
        reload()
    }

    private fun restorePath() {
        val saved = JSONArray(settings.getString("browserPath", "[]"))
        if (saved.length() == 0) return
        val root = library.roots().find { it.uri.toString() == saved.getJSONArray(0).getString(0) } ?: return
        path.add(root)
        for (i in 1 until saved.length()) {
            val item = saved.getJSONArray(i)
            path.add(LibraryEntry(Uri.parse(item.getString(0)), item.getString(1), true))
        }
    }

    private fun reload() {
        ready = false
        searching(false)
        val saved = JSONArray()
        path.forEach { saved.put(JSONArray().put(it.uri.toString()).put(it.name)) }
        settings.edit().putString("browserPath", saved.toString()).apply()
        updatePath()
        val current = path.lastOrNull()
        if (current == null) {
            cancelLoad()
            entries = library.roots()
            ready = true
            showEntries()
        } else {
            load({ library.list(current.uri) }) {
                entries = it
                ready = true
                showEntries()
            }
        }
    }

    private fun updatePath() {
        val trail = row()
        val names = listOf(getString(R.string.locations)) + path.map { it.name }
        names.forEachIndexed { depth, name ->
            if (depth > 0) trail.addView(label("/", 16).apply { setTextColor(getColor(R.color.muted)) })
            trail.addView(label(name, 15, depth == path.size).apply {
                setPadding(dp(8), 0, dp(8), 0)
                minimumHeight = dp(48)
                gravity = Gravity.CENTER_VERTICAL
                maxWidth = dp(192)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                if (depth < path.size) {
                    setTextColor(getColor(R.color.link))
                    pressable { upTo(depth) }
                }
            })
        }
        crumbs.removeAllViews()
        crumbs.addView(trail)
        crumbs.post { crumbs.scrollTo(trail.width, 0) }
    }

    private fun upTo(depth: Int) {
        path.subList(depth, path.size).clear()
        reload()
    }

    private fun showEntries(initial: Int = 0) {
        val roots = path.isEmpty()
        val empty = roots && entries.isEmpty()
        val query = search.text.toString().trim()
        val matching = if (query.isEmpty()) entries else entries.filter { it.name.contains(query, ignoreCase = true) }
        val shown = if (newest && !roots) sortedEntries(matching, true) else matching

        options.visibility = if (empty) GONE else VISIBLE
        connectButton.visibility = if (empty) GONE else VISIBLE
        searchButton.visibility = if (entries.isEmpty()) GONE else VISIBLE
        layoutButton.visibility = searchButton.visibility
        layoutButton.setImageResource(if (grid) R.drawable.list else R.drawable.grid)
        layoutButton.contentDescription = getString(if (grid) R.string.list_view else R.string.grid_view)
        hint.visibility = if (roots && shown.isNotEmpty()) VISIBLE else GONE
        sortButton.visibility = if (roots || entries.isEmpty()) GONE else VISIBLE
        val nameSort = getString(R.string.name_sort)
        val dateSort = getString(R.string.date_sort)
        sortButton.text = if (newest) dateSort else nameSort
        sortButton.contentDescription = getString(R.string.sort_action, sortButton.text, if (newest) nameSort else dateSort)

        listing.columnWidth = dp(112)
        listing.numColumns = if (grid) GridView.AUTO_FIT else 1
        files.submit(shown, grid, roots)
        listing.setSelection(initial.coerceAtLeast(0))
        listing.visibility = if (shown.isEmpty()) GONE else VISIBLE
        info.visibility = if (shown.isEmpty()) VISIBLE else GONE
        when {
            empty -> message(R.string.connect_prompt, R.string.connect_detail, true)
            shown.isEmpty() -> message(if (query.isBlank()) R.string.empty_directory else R.string.empty_search)
        }
    }

    private fun message(title: Int, detail: Int? = null, allowConnect: Boolean = false) {
        val panel = column().apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(20), dp(24), dp(20))
            if (allowConnect) addView(ImageView(context).apply {
                setImageResource(R.drawable.browser_folder)
            }, dp(64), dp(64))
            full(label(getString(title), if (allowConnect) 20 else 16, allowConnect).apply {
                gravity = Gravity.CENTER
            }, 16)
            if (detail != null) full(label(getString(detail), 15).apply {
                setTextColor(getColor(R.color.muted))
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.2f)
            }, 12)
            if (allowConnect) addView(action(R.string.connect, ::connect),
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(24) })
        }
        info.removeAllViews()
        info.addView(panel)
        info.visibility = VISIBLE
    }

    private fun searching(enabled: Boolean) {
        if (!enabled && searchBar.visibility == GONE) return
        val input = getSystemService(InputMethodManager::class.java)
        toolbar.visibility = if (enabled) GONE else VISIBLE
        searchBar.visibility = if (enabled) VISIBLE else GONE
        if (enabled) {
            search.requestFocus()
            input.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
        } else {
            input.hideSoftInputFromWindow(search.windowToken, 0)
            search.text.clear()
        }
    }

    @Suppress("DEPRECATION")
    private fun connect() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(picker, 1)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Platform document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        load({ library.connect(uri) }) { folder ->
            path.clear()
            path.add(folder)
            reload()
        }
    }

    private fun confirmDisconnect(entry: LibraryEntry) {
        val theme = if (dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
        AlertDialog.Builder(this, theme)
            .setTitle(R.string.disconnect)
            .setMessage(getString(R.string.disconnect_confirm, entry.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.disconnect) { _, _ ->
                load({ library.disconnect(entry.uri) }) { reload() }
            }.show()
    }

    private fun cancelLoad() {
        generation++
        job?.cancel(true)
        main.removeCallbacksAndMessages(null)
    }

    private fun <T> load(fetch: () -> T, display: (T) -> Unit) {
        cancelLoad()
        val token = generation
        ready = false
        searching(false)
        files.submit(emptyList(), grid, path.isEmpty())
        for (view in listOf(listing, info, hint, sortButton, layoutButton, searchButton, connectButton)) {
            view.visibility = GONE
        }
        main.postDelayed({ message(R.string.folder_loading) }, 250)
        job = worker.submit {
            val result = runCatching(fetch)
            main.post {
                if (generation != token || isDestroyed || isFinishing) return@post
                main.removeCallbacksAndMessages(null)
                result.fold(display) {
                    options.visibility = VISIBLE
                    message(R.string.folder_error, allowConnect = true)
                }
            }
        }
    }

    private fun back() {
        when {
            searchBar.visibility == VISIBLE -> searching(false)
            path.isNotEmpty() -> upTo(path.lastIndex)
            else -> finish()
        }
    }

    @Deprecated("Handle directory traversal before leaving the browser")
    override fun onBackPressed() = back()

    override fun onDestroy() {
        cancelLoad()
        worker.shutdownNow()
        files.close()
        super.onDestroy()
    }
}
