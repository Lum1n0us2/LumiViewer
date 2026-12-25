package io.github.lumi.viewer

import android.app.Activity
import android.app.Dialog
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import java.util.concurrent.Executors

internal class PasswordDialog(
    private val owner: Activity,
    private val stored: String?,
    private val unlock: Boolean,
    private val accept: (String?) -> Unit
) : Dialog(owner, if (unlock) R.style.Lumi else R.style.SettingsDialog) {
    private companion object {
        val worker = Executors.newSingleThreadExecutor()
    }

    private val current = stored?.let { field(if (unlock) R.string.lock_password else R.string.lock_current) }
    private val fresh = if (!unlock) field(R.string.lock_new) else null
    private val confirm = if (!unlock) field(R.string.lock_confirm) else null
    private val fields = listOfNotNull(current, fresh, confirm)
    private val title = when {
        unlock -> R.string.lock_open
        stored != null -> R.string.lock_change
        else -> R.string.lock_create
    }
    private val submit = context.action(title) { verify(remove = false) }
    private val disable = context.tab(R.string.lock_disable) { verify(remove = true) }

    private fun field(description: Int) = EditText(context).apply {
        setHint(description)
        setTextColor(context.getColor(R.color.ink))
        setHintTextColor(context.getColor(R.color.muted))
        minimumHeight = context.dp(56)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_NEXT
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setCanceledOnTouchOutside(false)
        val page = ScrollView(context).apply {
            isFillViewport = unlock
            setBackgroundColor(context.getColor(R.color.paper))
        }
        val form = context.column().apply {
            gravity = Gravity.CENTER_VERTICAL
            val pad = context.dp(24)
            setPadding(pad, pad, pad, pad)
            val heading = if (unlock) R.string.app_name else title
            full(context.label(context.getString(heading), if (unlock) 24 else 20, true).apply {
                isAccessibilityHeading = true
                if (!unlock) setTextColor(context.getColor(R.color.link))
            })
            val message = when {
                unlock -> R.string.lock_enter
                stored == null -> R.string.lock_help
                else -> R.string.lock_manage
            }
            full(context.label(context.getString(message)).apply { setTextColor(context.getColor(R.color.muted)) }, 12)
            for (field in fields) full(field, 12)
            full(submit, 24)
            if (!unlock && stored != null) full(disable, 8)
            if (!unlock) full(context.tab(R.string.settings_cancel) { cancel() }, 8)
        }
        fields.last().apply {
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_DONE) submit.performClick() else false
            }
        }
        val width = if (unlock) minOf(context.resources.displayMetrics.widthPixels, context.dp(480)) else MATCH_PARENT
        page.addView(form, FrameLayout.LayoutParams(width, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            if (unlock && Build.VERSION.SDK_INT >= 30) {
                setDecorFitsSystemWindows(false)
                page.setOnApplyWindowInsetsListener { view, insets ->
                    val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                    insets
                }
            }
        }
        setContentView(page)
        if (unlock) window?.setLayout(MATCH_PARENT, MATCH_PARENT) else window?.limitSettingsWidth()
        fields.first().requestFocus()
    }

    private fun EditText.characters(): CharArray =
        CharArray(text.length).also { TextUtils.getChars(text, 0, it.size, it, 0) }

    private fun EditText.showError(message: Int) {
        error = context.getString(message)
        requestFocus()
    }

    private fun busy(value: Boolean) {
        for (field in fields) field.isEnabled = !value
        submit.isEnabled = !value
        disable.isEnabled = !value
        submit.setText(if (value) R.string.lock_wait else title)
    }

    private fun verify(remove: Boolean) {
        if (!submit.isEnabled) return
        if (current != null && current.text.isBlank()) return current.showError(R.string.lock_required)
        if (!remove && fresh != null && confirm != null) {
            if (fresh.text.isBlank()) return fresh.showError(R.string.lock_required)
            if (!TextUtils.equals(fresh.text, confirm.text)) return confirm.showError(R.string.lock_mismatch)
        }
        val old = current?.characters()
        val next = if (!remove) fresh?.characters() else null
        busy(true)
        worker.execute {
            val result = try {
                val valid = stored == null || (old != null && PasswordVerifier.matches(old, stored))
                if (valid) Result.success(next?.let(PasswordVerifier::create))
                else Result.failure(IllegalArgumentException())
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                old?.fill('\u0000')
                next?.fill('\u0000')
            }
            owner.runOnUiThread {
                if (!isShowing || owner.isDestroyed || owner.isFinishing) return@runOnUiThread
                result.fold({ verifier ->
                    dismiss()
                    accept(verifier)
                }, { error ->
                    busy(false)
                    val message = if (error is IllegalArgumentException) R.string.lock_wrong else R.string.lock_failed
                    fields.first().showError(message)
                })
            }
        }
    }

    override fun onStop() {
        fields.forEach { it.text.clear() }
        super.onStop()
    }
}
