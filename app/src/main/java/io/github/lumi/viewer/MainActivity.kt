package io.github.lumi.viewer

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

class MainActivity : BrowserActivity() {
    override val isLauncher = true
    private val history by lazy { History(this) }
    private var displayedHistory: List<Recent>? = null
    private lateinit var folderTab: Button
    private lateinit var recentTab: Button
    private lateinit var folders: LinearLayout
    private lateinit var folderActions: FrameLayout
    private lateinit var recentScroll: ScrollView
    private lateinit var recent: LinearLayout

    override fun installBrowser(content: LinearLayout, actions: LinearLayout, state: Bundle?) {
        folders = content
        val page = column()
        val header = row().apply { setPadding(dp(4), 0, dp(4), 0) }
        folderTab = tab(R.string.folders) { selectTab(false) }
        recentTab = tab(R.string.recent) { selectTab(true) }
        val narrow = resources.configuration.screenWidthDp < 360
        header.addView(folderTab, LinearLayout.LayoutParams(0, WRAP_CONTENT, if (narrow) 2f else 1f))
        header.addView(recentTab, LinearLayout.LayoutParams(0, WRAP_CONTENT, if (narrow) 3f else 1f))
        // Keep tab positions stable when search, layout or both are hidden.
        folderActions = FrameLayout(this).apply { addView(actions) }
        header.addView(folderActions, dp(96), WRAP_CONTENT)
        header.addView(icon(if (dark) R.drawable.sun else R.drawable.moon,
            getString(if (dark) R.string.light else R.string.dark)) {
            val mode = if (dark) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
            settings.edit().putInt("theme", mode).apply()
            recreate()
        })
        header.addView(settingsButton())
        page.full(header)
        page.line()
        page.expand(folders)
        recent = column()
        recentScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(recent)
        }
        page.expand(recentScroll)
        setScreen(page, header)
        selectTab(state?.getBoolean("recentTab") == true)
    }

    private fun selectTab(showHistory: Boolean) {
        folderTab.markSelected(!showHistory)
        recentTab.markSelected(showHistory)
        if (showHistory && folders.hasFocus()) {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(folders.windowToken, 0)
            folders.clearFocus()
        }
        folders.visibility = if (showHistory) View.GONE else View.VISIBLE
        folderActions.visibility = if (showHistory) View.INVISIBLE else View.VISIBLE
        recentScroll.visibility = if (showHistory) View.VISIBLE else View.GONE
        if (showHistory) showRecent()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("recentTab", recentTab.isSelected)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Return to folders before leaving the app")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (recentTab.isSelected) selectTab(false) else super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        if (recentTab.isSelected) showRecent()
    }

    private fun showRecent() {
        val items = history.list()
        if (items == displayedHistory) return
        displayedHistory = items
        recent.removeAllViews()
        recent.setPadding(if (items.isEmpty()) dp(8) else dp(20), 0, dp(8), dp(16))
        recent.gravity = if (items.isEmpty()) Gravity.CENTER else Gravity.TOP
        if (items.isEmpty()) {
            recent.full(ImageView(this).apply { setImageResource(R.drawable.history) })
            recent.full(label(getString(R.string.empty), 17, true).apply { gravity = Gravity.CENTER }, 16)
            recent.addView(action(R.string.browse_folders) { selectTab(false) },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(20) })
        }
        for (item in items) {
            val line = row()
            val file = column().apply {
                pressable { open(item) }
                setPadding(0, dp(16), dp(8), dp(16))
            }
            file.full(label(item.name, 17, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            })
            val page = if (item.count > 1) "   ${item.index + 1} / ${item.count}" else ""
            file.full(label(item.format.uppercase() + page, 14).apply {
                typeface = Typeface.MONOSPACE
                setTextColor(getColor(if (item.count > 1) R.color.link else R.color.muted))
            }, 4)
            line.expand(file)
            line.addView(icon(R.drawable.close, getString(R.string.forget, item.name)) {
                history.remove(item.uri)
                showRecent()
                Toast.makeText(this, R.string.removed, Toast.LENGTH_SHORT).show()
            })
            recent.full(line)
            recent.line()
        }
    }

    private fun open(item: Recent) {
        val screen = if (item.uri.scheme == "lumi" && !hasStorageAccess()) BrowserActivity::class.java
            else ReaderActivity::class.java
        startActivity(Intent(this, screen).setData(item.uri).putExtra(IMAGE_FOLDER, item.folder?.toString()))
    }
}
