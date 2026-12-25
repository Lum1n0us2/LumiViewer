package io.github.lumi.viewer

import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppLockTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    private val prompt get() = ShadowDialog.getLatestDialog().also { assertTrue(it.isShowing) }
    private val Dialog.fields get() = views(window!!.decorView).filterIsInstance<EditText>().toList()

    private fun Dialog.press(label: Int) {
        views(window!!.decorView).filterIsInstance<Button>()
            .first { it.text.toString() == context.getString(label) }.performClick()
    }

    private fun await(condition: () -> Boolean) {
        repeat(1000) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Password check did not complete")
    }

    @Test fun settingChangingAndRemovingRequireMatchingPasswordsAndCurrentPassword() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { controller ->
            val screen = controller.get()
            var changes = 0
            screen.editAppPassword { changes++ }
            val setup = prompt
            val (password, confirmation) = setup.fields
            assertFalse(password.isSaveEnabled)
            assertTrue(setup.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            password.setText("처음 비밀번호")
            setup.press(R.string.lock_create)
            assertNotNull(confirmation.error)
            assertFalse(screen.hasAppPassword())
            confirmation.setText("처음 비밀번호")
            setup.press(R.string.lock_create)
            await { changes == 1 }
            assertTrue(screen.hasAppPassword())
            assertFalse(screen.settings.all.values.any { it.toString().contains("처음 비밀번호") })

            screen.editAppPassword { changes++ }
            val change = prompt
            val (old, fresh, confirm) = change.fields
            old.setText("다른 비밀번호")
            fresh.setText("새 비밀번호")
            confirm.setText("새 비밀번호")
            change.press(R.string.lock_change)
            await { old.error != null }
            assertEquals(1, changes)
            old.setText("처음 비밀번호")
            change.press(R.string.lock_change)
            await { changes == 2 }

            screen.editAppPassword { changes++ }
            val remove = prompt
            val current = remove.fields.first()
            current.setText("처음 비밀번호")
            remove.press(R.string.lock_disable)
            await { current.error != null }
            assertTrue(screen.hasAppPassword())
            current.setText("새 비밀번호")
            remove.press(R.string.lock_disable)
            await { changes == 3 }
            assertFalse(screen.hasAppPassword())
        }
    }

    @Test fun internalNavigationStaysUnlockedButReopeningAndExternalViewsAreProtected() {
        mountTestVolume(tmp.root)
        setAccess(false)
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { initial ->
            val screen = initial.get()
            fun label(id: Int) = views(screen.window.decorView).filterIsInstance<TextView>()
                .first { it.text.toString() == screen.getString(id) }
            assertTrue(screen.setting("비밀번호").performClick())
            prompt.fields.forEach { it.setText("암호") }
            prompt.press(R.string.lock_create)
            await { screen.hasAppPassword() }
            assertTrue(label(R.string.enabled).isShown)
            assertEquals("사용 중", screen.settingValue("내용 감추기"))
            screen.openSetting("내용 감추기")
            val privacy = views(prompt.window!!.decorView).filterIsInstance<Switch>().single()
            assertTrue(privacy.isChecked)
            assertFalse(privacy.isEnabled)
            prompt.dismiss()
            Robolectric.buildActivity(SettingsActivity::class.java).setup().use { other ->
                assertFalse(other.get().appLock.locked)
            }
        }
        Robolectric.buildActivity(MainActivity::class.java).setup().use { main ->
            val screen = main.get()
            val content = screen.findViewById<View>(android.R.id.content)
            var opened = false
            screen.appLock.whenUnlocked { opened = true }
            assertFalse(opened)
            assertEquals(View.INVISIBLE, content.visibility)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, content.importantForAccessibility)
            val first = prompt
            val current = first.fields.single()
            current.setText("오답")
            first.press(R.string.lock_open)
            await { current.error != null }
            assertTrue(screen.appLock.locked)
            assertFalse(opened)
            current.setText("암호")
            first.press(R.string.lock_open)
            await { opened }
            assertFalse(screen.appLock.locked)
            assertEquals(View.VISIBLE, content.visibility)
            main.pause().stop()
            assertEquals(View.INVISIBLE, content.visibility)
            main.restart().resume()
            assertTrue(screen.appLock.locked)
            val reopened = prompt
            assertTrue(reopened.fields.single().text.isEmpty())
            main.pause().stop()
            assertFalse(reopened.isShowing)
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("content://lumi-test/private.txt"))
        Robolectric.buildActivity(ExternalReaderActivity::class.java, intent).setup().use { reader ->
            val screen = reader.get()
            assertTrue(screen.appLock.locked)
            assertTrue(screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
            prompt.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(screen.isFinishing)
            assertTrue(History(screen).list().isEmpty())
        }
    }
}
