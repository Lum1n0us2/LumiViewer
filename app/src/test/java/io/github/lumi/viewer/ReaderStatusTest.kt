package io.github.lumi.viewer

import android.app.Activity
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import android.view.View
import android.widget.TextClock
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w320dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderStatusTest {
    @Test fun percentageUsesTheLastFacingPageAndReaches100OnlyAtTheEnd() {
        assertEquals(StatusPosition(1, 2, 5, 40), StatusPosition.pages(1, 2, 5))
        assertEquals(StatusPosition(3, 4, 5, 80), StatusPosition.pages(2, 2, 5))
        assertEquals(StatusPosition(5, 5, 5, 100), StatusPosition.pages(4, 2, 5))
        assertEquals(99, StatusPosition.pages(998, 1, 1000).percent)
        assertEquals(75, StatusPosition.pages(1, 1, 4, 1, 2).percent)
        assertEquals(100, StatusPosition.pages(0, 1, 1).percent)
    }

    @Test fun scrollingCountsAPartialLastScreenAndWeightsEachChapterOnce() {
        assertEquals(StatusPosition(1, 1, 3, 0), StatusPosition.scroll(0, 1200, 700, 0, 2))
        assertEquals(StatusPosition(2, 2, 3, 38), StatusPosition.scroll(900, 1200, 700, 0, 2))
        assertEquals(StatusPosition(3, 3, 3, 50), StatusPosition.scroll(1200, 1200, 700, 0, 2))
        assertEquals(StatusPosition(1, 1, 1, 100), StatusPosition.scroll(0, 0, 700, 1, 2))
        assertEquals(StatusPosition(2, 2, 2, 100), StatusPosition.scroll(700, 700, 700, 1, 2))
    }

    @Test fun allVisibleChoicesShowOnlyTheRequestedFields() {
        Robolectric.buildActivity(Activity::class.java).setup().use { c ->
            val screen = c.get()
            for (mode in StatusMode.entries.filterNot { it == StatusMode.HIDDEN }) {
                val bar = ReaderStatusBar(screen, mode)
                screen.setContentView(bar)
                bar.showFile("봄날.epub")
                bar.showPosition(StatusPosition.pages(2, 2, 8, 1, 2), 1, 2)
                val children = (0 until bar.childCount).map { bar.getChildAt(it) }
                val labels = children.filterIsInstance<TextView>().filterNot { it is TextClock }
                    .joinToString(" ") { it.text }
                val choice = screen.getString(mode.label)
                assertEquals(choice.contains("현재 시각"), children.any { it is TextClock })
                assertEquals(choice.contains("파일명"), labels.contains("봄날.epub"))
                assertEquals(choice.contains("페이지"), labels.contains("2/2장 3–4/8쪽"))
                assertEquals(choice.contains("진행률"), labels.contains("75%"))
            }
        }
    }

    @Test @Config(sdk = [29, 34])
    fun batteryTracksBroadcastsOnlyWhileAttachedAndLongNamesLeaveThePageVisible() {
        Robolectric.buildActivity(Activity::class.java).setup().use { c ->
            val screen = c.get()
            val bar = ReaderStatusBar(screen)
            screen.setContentView(bar)
            bar.showFile("저녁의 풍경 ".repeat(20) + ".zip")
            bar.showPosition(StatusPosition.pages(231, 1, 400))
            fun battery(level: Int) {
                screen.sendBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED)
                    .putExtra(BatteryManager.EXTRA_SCALE, 200).putExtra(BatteryManager.EXTRA_LEVEL, level))
                shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            }
            val gauge = bar.getChildAt(0)
            battery(160)
            assertEquals("배터리 80%", gauge.contentDescription)
            battery(150)
            assertEquals("배터리 75%", gauge.contentDescription)
            val name = bar.getChildAt(2) as TextView
            val page = bar.getChildAt(3) as TextView
            assertTrue(name.layout.getEllipsisCount(0) > 0)
            assertTrue(name.width > 0 && name.right <= page.left)
            assertEquals("232/400", page.text.toString())
            assertTrue(page.right <= bar.width)
            assertEquals(0, page.layout.getEllipsisCount(0))
            screen.setContentView(View(screen))
            battery(40)
            assertEquals("배터리 75%", gauge.contentDescription)
        }
    }
}
