package io.github.lumi.viewer

import android.graphics.Insets
import android.graphics.Rect
import android.os.Looper
import android.view.DisplayCutout
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.ImageButton
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w555dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TopControlsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup)
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
    }

    @Test fun cameraMovesOnlyTheObstructedLabelOrIconAndRemovingItRestoresTheRow() = checkToolbar(false)

    @Test @Config(qualifiers = "ko-rKR-w320dp-h600dp-mdpi")
    fun narrowToolbarKeepsTheSearchButtonBesideTheCamera() = checkToolbar(true)

    private fun checkToolbar(narrow: Boolean) {
        tmp.newFolder("Download")
        mountTestVolume(tmp.root)
        setAccess(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { c ->
            val home = c.get()
            val page = home.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val nodes = page.descendants()
            val folder = nodes.filterIsInstance<Button>().single { it.text == "폴더" }
            val recent = nodes.filterIsInstance<Button>().single { it.text == "최근 파일" }
            val search = nodes.filterIsInstance<ImageButton>().single { it.contentDescription == home.getString(R.string.search) }
            for (attempt in 0..100) {
                shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
                if (search.isShown && search.width > 0) break
                Thread.sleep(10)
            }
            assertTrue(search.isShown && search.width >= 48)
            fun gap(x: Int?) {
                val builder = WindowInsets.Builder()
                if (x != null) builder.setDisplayCutout(DisplayCutout(Insets.of(0, 32, 0, 0),
                    null, Rect(x - 13, 0, x + 13, 32), null, null))
                page.dispatchApplyWindowInsets(builder.build())
                shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS)
                assertEquals(0, page.paddingTop)
                assertEquals(0, (folder.parent as View).top)
            }
            gap(null)
            val original = Rect(recent.paddingLeft, recent.paddingTop, recent.paddingRight, recent.paddingBottom)
            val searchPadding = search.paddingTop
            val rowHeight = (folder.parent as View).height
            gap(page.width / 2)
            val coordinates = IntArray(2)
            if (narrow) {
                search.getLocationOnScreen(coordinates)
                assertEquals(48, search.width)
                assertEquals(rowHeight, (folder.parent as View).height)
                assertTrue(search.width - search.paddingLeft - search.paddingRight >= 18)
                assertTrue(coordinates[0] + search.width - search.paddingRight <= page.width / 2 - 13)
            } else {
                assertTrue(recent.right - recent.paddingRight <= page.width / 2 - 13 ||
                    recent.left + recent.paddingLeft >= page.width / 2 + 13)
            }
            assertEquals(searchPadding, search.paddingTop)
            search.getLocationOnScreen(coordinates)
            gap(coordinates[0] + search.width / 2)
            assertEquals(original, Rect(recent.paddingLeft, recent.paddingTop, recent.paddingRight, recent.paddingBottom))
            assertTrue(search.paddingTop >= 32)
            assertTrue(search.width >= 48 && search.height >= 48)
            gap(null)
            assertEquals(searchPadding, search.paddingTop)
        }
    }
}
