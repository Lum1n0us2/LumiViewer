package io.github.lumi.viewer

import android.app.AlertDialog
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.Toast

internal data class BookmarkItem(
    val mark: Bookmark,
    val target: Int?,
    val title: String,
    val detail: String? = null,
    val visibleSlot: Int? = null
)

internal fun ReaderActivity.bookmarkDialog(
    visible: List<BookmarkItem>,
    saved: () -> List<BookmarkItem>,
    add: (Bookmark) -> Unit,
    remove: (Bookmark) -> Unit,
    jump: (BookmarkItem) -> Unit
): AlertDialog {
    lateinit var dialog: AlertDialog
    val countLabel = label("", 14).apply { setTextColor(getColor(R.color.muted)) }
    val heading = column().apply {
        full(row().apply {
            setPadding(dp(20), dp(4), dp(4), dp(4))
            expand(label(getString(R.string.bookmarks), 20, true).apply { isAccessibilityHeading = true })
            addView(countLabel)
            addView(icon(R.drawable.close, getString(R.string.bookmark_close)) { dialog.dismiss() })
        })
        addView(View(context).apply { setBackgroundColor(getColor(R.color.link)) }, MATCH_PARENT, dp(1))
    }
    val list = ListView(this).apply {
        divider = ColorDrawable(getColor(R.color.rule))
        dividerHeight = 1
        isVerticalScrollBarEnabled = true
        itemsCanFocus = true
    }
    dialog = AlertDialog.Builder(this, R.style.SettingsDialog)
        .setCustomTitle(heading).setView(list).create()
    if (window.attributes.flags and FLAG_SECURE != 0) dialog.window?.addFlags(FLAG_SECURE)

    // Keep both the two-page actions and saved locations reachable in landscape.
    val rows = mutableListOf<() -> View>()
    val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup) = rows[position]()
    }

    fun addRow(item: BookmarkItem) = row().apply {
        val title = getString(R.string.bookmark_add, item.title)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        minimumHeight = dp(56)
        addView(ImageView(context).apply { setImageResource(R.drawable.bookmark_add) })
        expand(label(title, 16, true).apply {
            setPadding(dp(10), 0, 0, 0)
            setTextColor(getColor(R.color.link))
        })
        contentDescription = title
        pressable {
            add(item.mark)
            dialog.dismiss()
            Toast.makeText(context, getString(R.string.bookmark_added, item.title), Toast.LENGTH_SHORT).show()
        }
    }

    fun savedRow(item: BookmarkItem, confirm: () -> Unit) = row().apply {
        val description = listOfNotNull(item.title, item.detail).joinToString(", ")
        expand(column().apply {
            minimumHeight = dp(56)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(4), dp(10))
            val current = item.visibleSlot != null
            val caption = if (current) item.title + " · " + getString(R.string.bookmark_here) else item.title
            full(label(caption, 16, current).apply {
                if (current) setTextColor(getColor(R.color.link))
            })
            item.detail?.let { detail ->
                full(label(detail, 14).apply {
                    setTextColor(getColor(R.color.muted))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                }, 2)
            }
            if (item.target != null) {
                contentDescription = getString(R.string.bookmark_jump, description)
                pressable {
                    dialog.dismiss()
                    jump(item)
                }
            }
        })
        addView(icon(R.drawable.bookmark_delete, getString(R.string.bookmark_remove, item.title), confirm))
        setPadding(0, 0, dp(4), 0)
    }

    fun refresh(confirming: Bookmark? = null) {
        val items = saved()
        countLabel.text = getString(R.string.bookmark_count, items.size)
        rows.clear()
        for ((slot, item) in visible.withIndex()) {
            if (items.none { it.visibleSlot == slot }) rows.add { addRow(item) }
        }
        if (items.isEmpty()) rows.add {
            label(getString(R.string.bookmark_empty), 14).apply {
                setTextColor(getColor(R.color.muted))
                setPadding(dp(20), dp(16), dp(20), dp(20))
            }
        }
        for (item in items) rows.add {
            if (item.mark != confirming) savedRow(item) { refresh(item.mark) }
            else column().apply {
                setPadding(dp(20), dp(12), dp(12), 0)
                full(label(getString(R.string.bookmark_confirm, item.title), 16))
                full(row().apply {
                    gravity = Gravity.END
                    addView(tab(R.string.settings_cancel) { refresh() })
                    addView(tab(R.string.bookmark_delete) { remove(item.mark); refresh() }.apply {
                        setTextColor(getColor(R.color.link))
                    })
                })
            }
        }
        adapter.notifyDataSetChanged()
    }
    refresh()
    list.adapter = adapter
    return dialog.showAppDialog().also { it.window?.limitSettingsWidth() }
}
