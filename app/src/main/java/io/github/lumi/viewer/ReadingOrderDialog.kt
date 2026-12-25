package io.github.lumi.viewer

import android.app.AlertDialog
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.LinearLayout
import android.widget.ScrollView

// Each direction is an immediate action. There is no default selection to
// accidentally accept, and cancelling never opens a page or changes history.
internal fun ReaderActivity.readingOrderDialog(
    name: String,
    count: Int,
    pdf: Boolean,
    resumePage: Int?,
    onOrder: (ImageOrder) -> Unit
): AlertDialog {
    val config = resources.configuration
    val stacked = config.screenWidthDp / config.fontScale < 310
    val heading = column().apply {
        full(row().apply {
            setPadding(dp(20), dp(16), dp(20), dp(4))
            expand(label(getString(R.string.reading_order), 20, true).apply {
                isAccessibilityHeading = true
                setTextColor(getColor(R.color.link))
            })
            addView(label(getString(R.string.order_count, count), 14).apply {
                setTextColor(getColor(R.color.muted))
            })
        })
        full(label(name, 14).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(getColor(R.color.muted))
            setPadding(dp(20), 0, dp(20), dp(14))
        })
        addView(View(context).apply { setBackgroundColor(getColor(R.color.link)) }, MATCH_PARENT, dp(1))
    }
    val panel = column()
    val dialog = AlertDialog.Builder(this, R.style.SettingsDialog)
        .setTitle(R.string.reading_order)
        .setCustomTitle(heading)
        .setView(ScrollView(this).apply { addView(panel) })
        .setNegativeButton(R.string.settings_cancel) { _, _ -> finish() }
        .setOnCancelListener { finish() }
        .create()
    if (window.attributes.flags and FLAG_SECURE != 0) dialog.window?.addFlags(FLAG_SECURE)

    fun select(order: ImageOrder) {
        if (!dialog.isShowing) return
        dialog.dismiss()
        onOrder(order)
    }

    fun pair(criterion: Int, ascending: ImageOrder, descending: ImageOrder,
        low: Int = R.string.order_ascending, high: Int = R.string.order_descending) {
        val title = getString(criterion)
        val caption = label(title, 15, true).apply {
            setPadding(dp(20), if (stacked) dp(10) else 0, 0, 0)
        }
        val actions = row()
        fun option(order: ImageOrder, text: Int, direction: Int) {
            val hint = if (order == ImageOrder.ASCENDING && resumePage != null)
                getString(R.string.order_resume, resumePage) else null
            val description = getString(R.string.order_accessible_direction, title, getString(direction))
            actions.expand(tab(text) { select(order) }.apply {
                textSize = 15f
                minimumWidth = 0
                setTextColor(getColor(R.color.link))
                contentDescription = description
                if (hint != null) {
                    append("\n$hint")
                    if (Build.VERSION.SDK_INT >= 30) stateDescription = hint
                    else contentDescription = "$description, $hint"
                }
            })
        }
        option(ascending, low, R.string.order_ascending)
        option(descending, high, R.string.order_descending)
        if (stacked) {
            panel.full(caption)
            panel.full(actions)
        } else {
            panel.full(row().apply {
                expand(caption)
                addView(actions, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f))
            })
        }
        panel.line()
    }
    pair(if (pdf) R.string.order_pages else R.string.status_file, ImageOrder.ASCENDING, ImageOrder.DESCENDING)
    if (!pdf) {
        pair(R.string.order_modified, ImageOrder.MODIFIED_ASCENDING, ImageOrder.MODIFIED_DESCENDING,
            R.string.order_older, R.string.order_newer)
        pair(R.string.order_size, ImageOrder.SIZE_ASCENDING, ImageOrder.SIZE_DESCENDING,
            R.string.order_smaller, R.string.order_larger)
        pair(R.string.order_extension, ImageOrder.EXTENSION_ASCENDING, ImageOrder.EXTENSION_DESCENDING,
            R.string.order_a_z, R.string.order_z_a)
    }
    panel.full(row().apply {
        minimumHeight = dp(56)
        setPadding(dp(20), dp(10), dp(16), dp(10))
        val random = getString(R.string.order_random)
        val notice = getString(R.string.order_no_history)
        addView(label(random, 15, true).apply { setTextColor(getColor(R.color.link)) })
        expand(label(notice, 13).apply {
            setPadding(dp(12), 0, 0, 0)
            gravity = Gravity.END
            setTextColor(getColor(R.color.muted))
        })
        contentDescription = random
        if (Build.VERSION.SDK_INT >= 30) stateDescription = notice
        else contentDescription = "$random, $notice"
        pressable { select(ImageOrder.RANDOM) }
    })
    return dialog.showAppDialog().also { it.window?.limitSettingsWidth() }
}
