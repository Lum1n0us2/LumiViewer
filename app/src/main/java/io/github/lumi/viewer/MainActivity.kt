package io.github.lumi.viewer

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

class MainActivity : LumiActivity() {
    private val history by lazy { History(this) }
    private lateinit var recent: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(24)
        val page = column().apply { setPadding(pad, dp(32), pad, dp(24)) }
        val header = row()
        header.addView(ImageView(this).apply { setImageResource(R.drawable.book) }, dp(36), dp(36))
        header.expand(label(getString(R.string.app_name), 36, bold = true).apply {
            setPadding(dp(8), 0, 0, 0)
            letterSpacing = -0.04f
            isAccessibilityHeading = true
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(16, 36, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        })
        header.addView(icon(if (dark) R.drawable.sun else R.drawable.moon,
            getString(if (dark) R.string.light else R.string.dark)) {
            val mode = if (dark) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
            settings.edit().putInt("theme", mode).apply()
            recreate()
        })
        page.full(header)
        page.full(action(R.string.open, ::pickFile).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            compoundDrawablePadding = dp(12)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.folder, 0, 0, 0)
        }, 32)
        page.full(label(getString(R.string.recent), 21, bold = true).apply {
            isAccessibilityHeading = true
            setPadding(0, 0, 0, dp(16))
        }, 40)
        page.line()
        recent = column()
        page.full(recent)
        val width = minOf(resources.displayMetrics.widthPixels, dp(680))
        val scroll = ScrollView(this).apply {
            addView(page, FrameLayout.LayoutParams(width, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
        setScreen(FrameLayout(this).apply { addView(scroll, MATCH_PARENT, MATCH_PARENT) })
    }

    override fun onResume() {
        super.onResume()
        showRecent()
    }

    private fun showRecent() {
        recent.removeAllViews()
        val items = history.list()
        if (items.isEmpty()) {
            recent.full(ImageView(this).apply { setImageResource(R.drawable.history) }, 64)
            recent.full(label(getString(R.string.empty), 17, true).apply { gravity = Gravity.CENTER }, 16)
            recent.full(label(getString(R.string.formats), 14).apply {
                setTextColor(getColor(R.color.muted))
                gravity = Gravity.CENTER
            }, 8)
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

    @Suppress("DEPRECATION")
    private fun pickFile() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(picker, 1)
    }

    @Deprecated("Platform document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let { open(it) }
    }

    private fun open(uri: Uri) {
        startActivity(Intent(this, ReaderActivity::class.java).setData(uri))
    }
}
