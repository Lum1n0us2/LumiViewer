package io.github.lumi.viewer

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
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
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONArray
import java.util.concurrent.Executors
import java.util.concurrent.Future

open class BrowserActivity : LumiActivity() {
    companion object {
        const val EXTRA_LINKED = "linked"
    }

    // Only the private browser accepts navigation requests from within the app.
    protected open val isLauncher = false
    private val linked by lazy { !isLauncher && intent.getBooleanExtra(EXTRA_LINKED, false) }
    private var access: Boolean? = null
    private var restoredPath: String? = null
    private var restoredQuery: String? = null
    private val library by lazy { Library(applicationContext) }
    private val files by lazy { BrowserAdapter(this, library) }
    private val path = mutableListOf<LibraryEntry>()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var job: Future<*>? = null
    private var searchSignal: CancellationSignal? = null
    private var results: SearchResults? = null
    private var beforeSearch = 0
    private var generation = 0
    private var entries = emptyList<LibraryEntry>()
    private var grid = false
    private var coverEncoding = ZipEncoding.AUTO
    private var newest = false
    private var ready = false
    private var popup: AlertDialog? = null

    private lateinit var listing: GridView
    private lateinit var info: ScrollView
    private lateinit var searchBar: LinearLayout
    private lateinit var search: EditText
    private lateinit var toolbar: LinearLayout
    private lateinit var upButton: ImageButton
    private lateinit var crumbs: HorizontalScrollView
    private lateinit var searchStatus: TextView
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
        restoredQuery = state?.getString("searchQuery")
        val root = column()
        toolbar = row()
        upButton = icon(R.drawable.back, getString(R.string.back), ::back)
        if (!isLauncher) {
            toolbar.setPadding(dp(4), dp(4), dp(4), dp(4))
            toolbar.addView(upButton)
            toolbar.expand(label(getString(R.string.browser), 23, true).apply { isAccessibilityHeading = true })
        }
        searchButton = icon(R.drawable.search, getString(R.string.search)) { searching(true) }
        layoutButton = icon(R.drawable.grid, getString(R.string.grid_view)) {
            grid = !grid
            settings.edit().putBoolean("browserGrid", grid).apply()
            showEntries(listing.firstVisiblePosition)
        }
        connectButton = if (linked) icon(R.drawable.connect, getString(R.string.connect), ::connect)
            else icon(R.drawable.storage, getString(R.string.storage_locations), ::chooseStorage)
        toolbar.addView(searchButton)
        toolbar.addView(layoutButton)
        if (!isLauncher) {
            toolbar.addView(connectButton)
            root.full(toolbar)
        }

        searchBar = row().apply {
            visibility = GONE
            setPadding(dp(16), dp(4), dp(4), dp(4))
        }
        search = EditText(this).apply {
            hint = getString(if (linked) R.string.search_linked_hint else R.string.search_hint)
            setTextColor(getColor(R.color.ink))
            setHintTextColor(getColor(R.color.muted))
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
                true
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (ready) startSearch(s.toString().trim())
                }
            })
        }
        searchBar.expand(search)
        searchBar.addView(icon(R.drawable.close, getString(R.string.search_close)) { searching(false) })
        root.full(searchBar)
        if (!isLauncher) root.line()
        options = row().apply {
            visibility = GONE
            setPadding(dp(8), 0, dp(4), 0)
        }
        if (isLauncher) options.addView(upButton)
        crumbs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        options.expand(crumbs)
        searchStatus = label("", 14).apply {
            visibility = GONE
            setPaddingRelative(dp(8), 0, dp(4), 0)
            setTextColor(getColor(R.color.muted))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        options.expand(searchStatus)
        sortButton = label("", 14, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            minimumWidth = dp(64)
            setTextColor(getColor(R.color.link))
            pressable {
                newest = !newest
                settings.edit().putBoolean("browserNewest", newest).apply()
                val hits = results
                if (hits == null) showEntries() else startSearch(search.text.toString().trim(), resort = hits)
            }
        }
        options.addView(sortButton)
        options.addView(icon(R.drawable.refresh, getString(R.string.refresh)) {
            if (results != null) startSearch(search.text.toString().trim()) else reload()
        })
        if (isLauncher) options.addView(connectButton)
        root.full(options)
        listing = GridView(this).apply {
            adapter = files
            setPadding(dp(8), 0, dp(8), dp(8))
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = ColorDrawable(if (dark) 0x3383b6ff else 0x190066ff)
            setOnItemClickListener { _, _, position, _ ->
                val entry = files.getItem(position)
                val parent = results?.parents?.get(entry.uri)
                if (entry.isFolder) {
                    if (parent != null) {
                        path.clear()
                        path.addAll(parent)
                    }
                    path.add(entry)
                    reload()
                } else {
                    val open = Intent(this@BrowserActivity, ReaderActivity::class.java).setData(entry.uri)
                    if (entry.format in imageExtensions) {
                        open.putExtra(IMAGE_FOLDER, (parent ?: path).lastOrNull()?.uri?.toString())
                    }
                    startActivity(open)
                }
            }
            setOnItemLongClickListener { _, _, position, _ ->
                if (!linked || path.isNotEmpty() || results != null) return@setOnItemLongClickListener false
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
        installBrowser(root, toolbar, state)
        if (linked) {
            restorePath(settings.getString("browserPath", "[]"), library.roots())
            reload()
        } else {
            restoredPath = state?.getString("storagePath")
        }
    }

    protected open fun installBrowser(content: LinearLayout, actions: LinearLayout, state: Bundle?) {
        setScreen(content, actions)
    }

    override fun onResume() {
        super.onResume()
        if (!linked) checkStorage()
        val encoding = zipEncoding()
        if (coverEncoding != encoding) {
            coverEncoding = encoding
            files.clearPreviews()
            files.notifyDataSetChanged()
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == STORAGE_REQUEST) checkStorage()
    }

    private fun checkStorage() {
        val granted = hasStorageAccess()
        if (access == granted) return
        access = granted
        if (!granted) {
            cancelLoad()
            restoredQuery = null
            ready = false
            searching(false)
            path.clear()
            entries = emptyList()
            files.clearPreviews()
            files.submit(emptyList(), grid, false)
            for (view in listOf(listing, options, searchButton, layoutButton, connectButton, hint)) {
                view.visibility = GONE
            }
            val detail = if (Build.VERSION.SDK_INT >= 30) R.string.all_files_detail else R.string.legacy_access_detail
            message(R.string.storage_access, detail, R.string.allow_access, ::requestStorageAccess)
            return
        }
        val recent = if (isLauncher) null else intent.data
        if (recent?.scheme == "lumi") {
            startActivity(Intent(this, ReaderActivity::class.java).setData(recent)
                .putExtra(IMAGE_FOLDER, intent.getStringExtra(IMAGE_FOLDER)))
            finish()
        } else openStorage()
    }

    private fun openStorage() {
        load({ SharedStorage.volumes(applicationContext) }) { volumes ->
            path.clear()
            restorePath(restoredPath, volumes)
            restoredPath = null
            if (path.isEmpty()) path.add(volumes.first())
            reload()
        }
    }

    private fun linkedFolders() {
        startActivity(Intent(this, BrowserActivity::class.java).putExtra(EXTRA_LINKED, true))
    }

    private fun chooseStorage() {
        // Recheck mounted volumes each time so that inserted and removed SD cards are reflected.
        val token = generation
        worker.execute {
            val volumes = runCatching { SharedStorage.volumes(applicationContext) }.getOrDefault(emptyList())
            main.post {
                if (isFinishing || isDestroyed || appLocked || token != generation) return@post
                val labels = volumes.map { it.name } + getString(R.string.locations)
                popup = AlertDialog.Builder(this, dialogTheme)
                    .setTitle(R.string.storage_locations)
                    .setItems(labels.toTypedArray()) { _, index ->
                        if (index == volumes.size) linkedFolders()
                        else {
                            path.clear()
                            path.add(volumes[index])
                            reload()
                        }
                    }.create().showAppDialog()
            }
        }
    }

    private fun encodedPath() = JSONArray().apply {
        path.forEach { put(JSONArray().put(it.uri.toString()).put(it.name)) }
    }.toString()

    override fun onSaveInstanceState(outState: Bundle) {
        if (!linked) outState.putString("storagePath", encodedPath())
        if (searchBar.visibility == VISIBLE) outState.putString("searchQuery", search.text.toString())
        super.onSaveInstanceState(outState)
    }

    private fun restorePath(serialized: String?, roots: List<LibraryEntry>) {
        val saved = JSONArray(serialized ?: return)
        if (saved.length() == 0) return
        val root = roots.find { it.uri.toString() == saved.getJSONArray(0).getString(0) } ?: return
        path.add(root)
        for (i in 1 until saved.length()) {
            val item = saved.getJSONArray(i)
            path.add(LibraryEntry(Uri.parse(item.getString(0)), item.getString(1), true))
        }
    }

    private fun reload() {
        ready = false
        files.clearPreviews()
        searching(false)
        if (linked) settings.edit().putString("browserPath", encodedPath()).apply()
        updatePath()
        val current = path.lastOrNull()
        if (current == null) {
            cancelLoad()
            entries = library.roots()
            ready = true
            showEntries()
        } else {
            load({ if (linked) library.list(current.uri) else SharedStorage.list(applicationContext, current.uri) }) {
                entries = it
                ready = true
                showEntries()
            }
        }
    }

    private fun updatePath() {
        showPathControls(true)
        val trail = row()
        val names = (if (linked) listOf(getString(R.string.locations)) else emptyList()) + path.map { it.name }
        names.forEachIndexed { depth, name ->
            val target = if (linked) depth else depth + 1
            if (depth > 0) trail.addView(label("/", 16).apply { setTextColor(getColor(R.color.muted)) })
            trail.addView(label(name, 15, target == path.size).apply {
                setPadding(dp(8), 0, dp(8), 0)
                minimumHeight = dp(48)
                gravity = Gravity.CENTER_VERTICAL
                maxWidth = dp(192)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                if (target < path.size) {
                    setTextColor(getColor(R.color.link))
                    pressable { upTo(target) }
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

    private fun showPathControls(show: Boolean) {
        if (isLauncher) upButton.visibility = if (show && path.size > 1) VISIBLE else GONE
        crumbs.visibility = if (show) VISIBLE else GONE
        searchStatus.visibility = if (show) GONE else VISIBLE
    }

    private fun startSearch(query: String, resort: SearchResults? = null) {
        cancelLoad()
        if (query.isEmpty()) {
            showEntries(beforeSearch)
            return
        }
        val token = generation
        val signal = CancellationSignal()
        searchSignal = signal
        val byDate = newest
        showEntries(matches = resort ?: SearchResults(emptyList(), emptyMap(), false), running = true)
        fun display(hits: SearchResults, running: Boolean) {
            main.post {
                if (generation != token || isDestroyed || isFinishing) return@post
                if (!linked && !hasStorageAccess()) {
                    checkStorage()
                    return@post
                }
                showEntries(matches = hits, running = running)
            }
        }
        main.postDelayed({
            job = worker.submit {
                val hits = try {
                    if (resort != null) {
                        resort.copy(entries = sortedEntries(resort.entries, byDate, signal))
                    } else {
                        searchStorage(applicationContext, linked, query, byDate, signal) { display(it, true) }
                    }
                } catch (_: Exception) {
                    if (signal.isCanceled) return@submit
                    SearchResults(emptyList(), emptyMap(), true)
                }
                if (!signal.isCanceled) display(hits, false)
            }
        }, if (resort == null) 250L else 0L)
    }

    private fun showEntries(initial: Int = 0, matches: SearchResults? = null, running: Boolean = false) {
        results = matches
        val roots = matches == null && path.isEmpty()
        val empty = roots && entries.isEmpty()
        val shown = matches?.entries ?: if (newest && !roots) sortedEntries(entries, true) else entries
        val asGrid = grid && matches == null

        showPathControls(matches == null)
        if (matches != null) {
            val scope = getString(if (linked) R.string.locations else R.string.search_scope)
            searchStatus.text = when {
                running -> getString(R.string.search_running, scope)
                matches.incomplete -> getString(R.string.search_incomplete, shown.size)
                else -> getString(R.string.search_count, scope, shown.size)
            }
        }

        options.visibility = if (empty) GONE else VISIBLE
        connectButton.visibility = if (empty || matches != null) GONE else VISIBLE
        searchButton.visibility = if (empty) GONE else VISIBLE
        layoutButton.visibility = if (entries.isEmpty()) GONE else VISIBLE
        layoutButton.setImageResource(if (grid) R.drawable.list else R.drawable.grid)
        layoutButton.contentDescription = getString(if (grid) R.string.list_view else R.string.grid_view)
        hint.visibility = if (roots && shown.isNotEmpty()) VISIBLE else GONE
        sortButton.visibility = if (roots || shown.isEmpty() || running) GONE else VISIBLE
        val nameSort = getString(R.string.name_sort)
        val dateSort = getString(R.string.date_sort)
        sortButton.text = if (newest) dateSort else nameSort
        sortButton.contentDescription = getString(R.string.sort_action, sortButton.text, if (newest) nameSort else dateSort)

        listing.columnWidth = dp(100)
        listing.numColumns = if (asGrid) GridView.AUTO_FIT else 1
        files.submit(shown, asGrid, roots, matches?.parents.orEmpty())
        listing.setSelection(initial.coerceAtLeast(0))
        listing.visibility = if (shown.isEmpty()) GONE else VISIBLE
        info.visibility = if (shown.isEmpty() && !running) VISIBLE else GONE
        when {
            empty -> message(R.string.connect_prompt, R.string.connect_detail, R.string.connect, ::connect)
            shown.isEmpty() && !running -> message(if (matches == null) R.string.empty_directory else R.string.empty_search)
        }
        restoredQuery?.let {
            restoredQuery = null
            if (!empty) {
                searching(true)
                search.setText(it)
                search.setSelection(it.length)
            }
        }
    }

    private fun message(title: Int, detail: Int? = null, button: Int? = null, click: () -> Unit = {}) {
        val panel = column().apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(20), dp(24), dp(20))
            if (button != null) addView(ImageView(context).apply {
                setImageResource(R.drawable.browser_folder)
            }, dp(64), dp(64))
            full(label(getString(title), if (button != null) 20 else 16, button != null).apply {
                gravity = Gravity.CENTER
            }, 16)
            if (detail != null) full(label(getString(detail), 15).apply {
                setTextColor(getColor(R.color.muted))
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.2f)
            }, 12)
            if (button != null) addView(action(button, click),
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(24) })
            if (button == R.string.allow_access) addView(label(getString(R.string.use_linked), 15, true).apply {
                setTextColor(getColor(R.color.link))
                minimumHeight = dp(48)
                gravity = Gravity.CENTER
                pressable(clicked = ::linkedFolders)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8) })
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
            beforeSearch = listing.firstVisiblePosition
            if (search.isShown) {
                search.requestFocus()
                input.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            input.hideSoftInputFromWindow(search.windowToken, 0)
            results = null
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
        popup = AlertDialog.Builder(this, dialogTheme)
            .setTitle(R.string.disconnect)
            .setMessage(getString(R.string.disconnect_confirm, entry.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.disconnect) { _, _ ->
                load({ library.disconnect(entry.uri) }) { reload() }
            }.create().showAppDialog()
    }

    private fun cancelLoad() {
        generation++
        searchSignal?.cancel()
        searchSignal = null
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
                    if (linked) {
                        options.visibility = VISIBLE
                        message(R.string.folder_error, button = R.string.connect, click = ::connect)
                    } else if (!hasStorageAccess()) {
                        checkStorage()
                    } else {
                        options.visibility = if (path.isEmpty()) GONE else VISIBLE
                        connectButton.visibility = VISIBLE
                        message(R.string.storage_error, button = R.string.storage_retry, click = ::openStorage)
                    }
                }
            }
        }
    }

    private fun back() {
        when {
            searchBar.visibility == VISIBLE -> searching(false)
            path.size > (if (linked) 0 else 1) -> upTo(path.lastIndex)
            else -> finish()
        }
    }

    @Deprecated("Handle directory traversal before leaving the browser")
    override fun onBackPressed() = back()

    override fun onStop() {
        popup?.dismiss()
        popup = null
        super.onStop()
    }

    override fun onDestroy() {
        cancelLoad()
        worker.shutdownNow()
        files.close()
        super.onDestroy()
    }
}
