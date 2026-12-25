package io.github.lumi.viewer

import android.app.Dialog
import android.content.Context
import android.view.View
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

private const val PASSWORD = "appPasswordV1"

internal fun Context.hasAppPassword() = settings.contains(PASSWORD)

internal fun LumiActivity.editAppPassword(onChanged: () -> Unit) = appLock.edit(onChanged)

// Only the salted verifier is persistent. An unlocked session belongs to the
// foreground app, not a saved Activity or a launch intent.
internal object PasswordVerifier {
    private const val SALT_SIZE = 16

    private fun derive(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun create(password: CharArray): String {
        val salt = ByteArray(SALT_SIZE).also { SecureRandom().nextBytes(it) }
        return Base64.getEncoder().encodeToString(salt + derive(password, salt))
    }

    fun matches(password: CharArray, stored: String): Boolean {
        val data = Base64.getDecoder().decode(stored)
        if (data.size != SALT_SIZE + 32) return false
        val key = derive(password, data.copyOf(SALT_SIZE))
        return MessageDigest.isEqual(key, data.copyOfRange(SALT_SIZE, data.size))
    }
}

internal class AppLock(private val owner: LumiActivity) {
    private companion object {
        var started = 0
        var unlocked = false
    }

    private var prompt: Dialog? = null
    private var pending: (() -> Unit)? = null
    val locked get() = !unlocked && owner.hasAppPassword()

    fun whenUnlocked(action: () -> Unit) {
        if (locked) pending = action else action()
    }

    private fun cover(hide: Boolean) {
        owner.findViewById<View>(android.R.id.content)?.apply {
            visibility = if (hide) View.INVISIBLE else View.VISIBLE
            importantForAccessibility = if (hide) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    }

    private fun reveal() {
        cover(false)
        val action = pending
        pending = null
        action?.invoke()
    }

    fun start() {
        started++
        if (!locked) return reveal()
        cover(true)
        show(unlock = true) { reveal() }
    }

    fun stop() {
        if (owner.hasAppPassword()) cover(true)
        prompt?.dismiss()
        prompt = null
        // Internal navigation starts the next Activity before stopping this one.
        if (--started == 0 && !owner.isChangingConfigurations) unlocked = false
    }

    fun edit(onChanged: () -> Unit) {
        if (!locked) show(unlock = false, onChanged)
    }

    private fun show(unlock: Boolean, onChanged: () -> Unit) {
        if (prompt?.isShowing == true) return
        val stored = owner.settings.getString(PASSWORD, null)
        val dialog = PasswordDialog(owner, stored, unlock) { next ->
            if (owner.settings.getString(PASSWORD, null) == stored) {
                if (!unlock) owner.settings.edit().putString(PASSWORD, next).apply()
                unlocked = true
                onChanged()
            } else if (unlock) owner.recreate()
        }
        prompt = dialog
        if (unlock) dialog.setOnCancelListener { owner.finish() }
        dialog.showAppDialog()
    }
}
