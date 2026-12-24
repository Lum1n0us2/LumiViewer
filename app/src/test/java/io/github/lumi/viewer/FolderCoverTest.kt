package io.github.lumi.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.GridView
import android.widget.ImageView
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FolderCoverTest {
    @get:Rule val storage = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun mount() {
        mountTestVolume(storage.root)
        setAccess(true)
    }

    private fun File.image(name: String, color: Int) {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        resolve(name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun View.allViews(): Sequence<View> = sequence {
        yield(this@allViews)
        if (this@allViews is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).allViews())
        }
    }

    private fun View.images() = allViews().filterIsInstance<ImageView>().toList()

    private fun await(description: String, condition: () -> Boolean) {
        repeat(250) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(10)
        }
        fail(description)
    }

    private fun ImageView.color(): Int? {
        val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return null
        val readable = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false)
            else bitmap
        return readable.getPixel(0, 0)
    }

    @Test fun firstReadableImageAppearsInListAndGridAndRefreshPicksUpANewCover() {
        val folder = storage.newFolder("만화")
        folder.image("10.png", Color.RED)
        folder.image("2.PNG", Color.BLUE)
        folder.resolve("1.jpg").writeText("not an image")
        folder.image(".0.png", Color.YELLOW)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            val content = home.findViewById<View>(android.R.id.content)
            val grid = content.allViews().filterIsInstance<GridView>().single()
            fun icon() = grid.getChildAt(0)?.images()?.firstOrNull()
            fun tap(label: String) = content.allViews().first { it.isShown && it.contentDescription == label }.performClick()
            await("목록의 표지") { icon()?.color() == Color.BLUE }
            assertEquals(ImageView.ScaleType.CENTER_CROP, icon()?.scaleType)
            assertEquals(View.VISIBLE, grid.getChildAt(0).images().last().visibility)
            assertTrue(tap("격자로 보기"))
            await("격자의 표지") { grid.numColumns > 1 && icon()?.color() == Color.BLUE }
            folder.image("0.png", Color.GREEN)
            assertTrue(tap("새로고침"))
            await("갱신된 표지") { icon()?.color() == Color.GREEN }
            assertTrue(grid.performItemClick(grid.getChildAt(0), 0, 0))
            await("표지를 누르면 폴더 열기") {
                grid.count == 5 && (grid.getItemAtPosition(0) as LibraryEntry).isFolder.not()
            }
            assertNull(shadowOf(home).nextStartedActivity)
            assertTrue(History(home).list().isEmpty())
        }
    }

    @Test fun recycledRowClearsTheCoverAndFolderMarkWhenRebound() {
        storage.newFolder("A").image("cover.png", Color.CYAN)
        storage.newFolder("B")
        storage.root.image("standalone.png", Color.RED)
        val parent = GridView(app)
        val adapter = BrowserAdapter(app, Library(app))
        try {
            val root = SharedStorage.volumes(app).first()
            adapter.submit(SharedStorage.list(app, root.uri), grid = false, roots = false)
            val row = adapter.getView(0, null, parent)
            val (icon, badge) = row.images()
            await("표지 표시") { icon.color() == Color.CYAN }
            assertEquals(View.VISIBLE, badge.visibility)
            assertSame(row, adapter.getView(1, row, parent))
            assertNull(icon.color())
            assertEquals(View.INVISIBLE, badge.visibility)
            assertSame(row, adapter.getView(2, row, parent))
            await("단일 이미지") { icon.color() == Color.RED }
            assertEquals(ImageView.ScaleType.FIT_CENTER, icon.scaleType)
            assertEquals(View.INVISIBLE, badge.visibility)
        } finally {
            adapter.close()
        }
    }
}
