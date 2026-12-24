package io.github.lumi.viewer

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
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
        header.expand(folderTab)
        header.expand(recentTab)
        // Keep tab positions stable when search, layout or both are hidden.
        folderActions = FrameLayout(this).apply { addView(actions) }
        header.addView(folderActions, dp(96), WRAP_CONTENT)
        header.addView(icon(if (dark) R.drawable.sun else R.drawable.moon,
            getString(if (dark) R.string.light else R.string.dark)) {
            val mode = if (dark) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
            settings.edit().putInt("theme", mode).apply()
            recreate()
        })
        page.full(header)
        page.line()
        page.expand(folders)
        recent = column()
        recentScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(recent)
        }
        page.expand(recentScroll)
        setScreen(page)
        selectTab(state?.getBoolean("recentTab") == true)
    }

    private fun tab(title: Int, clicked: () -> Unit) = Button(this).apply {
        setText(title)
        textSize = 16f
        isAllCaps = false
        stateListAnimator = null
        elevation = 0f
        minimumHeight = dp(52)
        pressable(clicked = clicked)
        setPadding(0, dp(8), 0, dp(8))
    }

    private fun Button.markSelected(active: Boolean) {
        isSelected = active
        setTextColor(getColor(if (active) R.color.link else R.color.muted))
        typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        foreground = if (active) LayerDrawable(arrayOf(ColorDrawable(getColor(R.color.link)))).apply {
            setLayerHeight(0, dp(3))
            setLayerGravity(0, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
        } else null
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
                pressable { open(item.uri) }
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

    private fun open(uri: Uri) {
        if (uri.scheme == "lumi" && !hasStorageAccess()) {
            startActivity(Intent(this, BrowserActivity::class.java).setData(uri))
        } else {
            startActivity(Intent(this, ReaderActivity::class.java).setData(uri))
        }
    }
}
