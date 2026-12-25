package io.github.lumi.viewer

import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.CancellationSignal
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Column
import android.provider.DocumentsProvider
import android.view.View
import android.view.ViewGroup
import android.widget.GridView
import android.widget.ImageView
import java.io.File
import java.io.FileDescriptor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowStatFs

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

    private fun File.archive(color: Int) {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        ZipOutputStream(outputStream()).use { zip ->
            for ((name, fill) in listOf("10.png" to Color.RED, "1.jpg" to null, "2.PNG" to color)) {
                zip.putNextEntry(ZipEntry(name))
                if (fill == null) zip.write("invalid image".toByteArray()) else {
                    bitmap.eraseColor(fill)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip))
                }
                zip.closeEntry()
            }
        }
    }

    private fun ImageView.assertIcon(resource: Int) {
        fun render(icon: Drawable): Bitmap {
            val image = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            val saved = icon.copyBounds()
            icon.setBounds(0, 0, image.width, image.height)
            icon.draw(Canvas(image))
            icon.bounds = saved
            return image
        }
        assertTrue(render(checkNotNull(context.getDrawable(resource))).sameAs(render(checkNotNull(drawable))))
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

    @Test fun zipUsesTheFirstReadablePageInListAndGridAndOpensAsAnArchive() {
        val archive = storage.newFile("만화.ZIP").apply { archive(Color.BLUE) }
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val home = controller.get()
            val content = home.findViewById<View>(android.R.id.content)
            val grid = content.allViews().filterIsInstance<GridView>().single()
            fun tap(label: String) = content.allViews().first { it.isShown && it.contentDescription == label }.performClick()
            fun checkCover(columns: Boolean, color: Int) {
                await("ZIP 표지") {
                    (grid.numColumns > 1) == columns && grid.getChildAt(0)?.images()?.firstOrNull()?.color() == color
                }
                val (icon, badge) = grid.getChildAt(0).images()
                assertEquals(ImageView.ScaleType.CENTER_CROP, icon.scaleType)
                assertEquals(108, (icon.drawable as BitmapDrawable).bitmap.height)
                assertTrue(badge.isShown && badge.width in 1 until icon.width)
                badge.assertIcon(R.drawable.browser_zip)
            }
            checkCover(false, Color.BLUE)
            assertTrue(tap("격자로 보기"))
            checkCover(true, Color.BLUE)
            archive.archive(Color.GREEN)
            assertTrue(tap("새로고침"))
            checkCover(true, Color.GREEN)
            assertTrue(History(home).list().isEmpty())
            assertTrue(grid.performItemClick(grid.getChildAt(0), 0, 0))
            val intent = shadowOf(home).nextStartedActivity
            assertEquals(ReaderActivity::class.java.name, intent.component?.className)
            assertEquals(archive.name, intent.data?.lastPathSegment)
            assertFalse(intent.hasExtra(IMAGE_FOLDER))
        }
    }

    @Test fun recycledRowSwitchesBetweenCachedZipAndFolderBadgesAndClearsEmptyZip() {
        storage.newFolder("A").image("cover.png", Color.CYAN)
        storage.newFile("B.zip").archive(Color.BLUE)
        storage.newFile("C.zip")
        val parent = GridView(app)
        val adapter = BrowserAdapter(app, Library(app))
        try {
            val root = SharedStorage.volumes(app).first()
            adapter.submit(SharedStorage.list(app, root.uri), grid = true, roots = false)
            val row = adapter.getView(1, null, parent)
            val (icon, badge) = row.images()
            await("ZIP 표지") { icon.color() == Color.BLUE }
            val cached = (icon.drawable as BitmapDrawable).bitmap
            badge.assertIcon(R.drawable.browser_zip)
            assertSame(row, adapter.getView(0, row, parent))
            await("폴더 표지") { icon.color() == Color.CYAN }
            badge.assertIcon(R.drawable.browser_folder)
            assertSame(row, adapter.getView(1, row, parent))
            assertSame(cached, (icon.drawable as BitmapDrawable).bitmap)
            badge.assertIcon(R.drawable.browser_zip)
            assertSame(row, adapter.getView(2, row, parent))
            icon.assertIcon(R.drawable.browser_zip)
            assertEquals(ImageView.ScaleType.CENTER_INSIDE, icon.scaleType)
            assertEquals(View.INVISIBLE, badge.visibility)
        } finally {
            adapter.close()
        }
    }

    @Test fun linkedZipWithUnknownSizeLoadsAndLateResultsCannotOverwriteARecycledCell() {
        val slow = storage.newFile("slow.zip").apply { archive(Color.BLUE) }
        val ready = storage.newFile("ready.zip").apply { archive(Color.MAGENTA) }
        val provider = Archives(slow, ready)
        val tree = DocumentsContract.buildTreeDocumentUri("lumi.archives", "books")
        provider.attachInfo(app, ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        ShadowContentResolver.registerProviderInternal(tree.authority, provider)
        ShadowStatFs.registerStats(app.cacheDir, 100_000, 90_000, 80_000)
        val library = Library(app)
        val root = library.connect(tree)
        val entries = library.list(root.uri)
        val parent = GridView(app)
        val adapter = BrowserAdapter(app, library)
        try {
            adapter.submit(entries, grid = false, roots = false)
            val row = adapter.getView(0, null, parent)
            val (icon, badge) = row.images()
            assertTrue(provider.opening.await(3, TimeUnit.SECONDS))
            assertSame(row, adapter.getView(1, row, parent))
            await("연결한 폴더의 ZIP 표지") { icon.color() == Color.MAGENTA }
            provider.release.countDown()
            await("취소한 ZIP 파일 닫기") { provider.oldDescriptor?.valid() == false }
            assertEquals(Color.MAGENTA, icon.color())
            assertEquals(ImageView.ScaleType.CENTER_CROP, icon.scaleType)
            badge.assertIcon(R.drawable.browser_zip)
            assertTrue(History(app).list().isEmpty())
        } finally {
            provider.release.countDown()
            adapter.close()
            ShadowStatFs.unregisterStats(app.cacheDir)
        }
    }

    private class Archives(private val slow: File, private val ready: File) : DocumentsProvider() {
        val opening = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var oldDescriptor: FileDescriptor? = null

        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(arrayOf("root_id"))
        override fun isChildDocument(parentDocumentId: String, documentId: String) = parentDocumentId == "books"
        private fun rows() = MatrixCursor(arrayOf(Column.COLUMN_DOCUMENT_ID, Column.COLUMN_DISPLAY_NAME, Column.COLUMN_MIME_TYPE))
        override fun queryDocument(documentId: String, projection: Array<out String>?) = rows().apply {
            addRow(arrayOf("books", "연결한 책", Column.MIME_TYPE_DIR))
        }
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?,
            sortOrder: String?) = rows().apply {
            addRow(arrayOf("slow", "1.zip", "application/zip"))
            addRow(arrayOf("ready", "2.zip", "application/zip"))
        }
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            if (documentId == "slow") {
                // Some providers finish opening a file even after cancellation.
                opening.countDown()
                check(release.await(6, TimeUnit.SECONDS))
                return ParcelFileDescriptor.open(slow, ParcelFileDescriptor.MODE_READ_ONLY).also {
                    oldDescriptor = it.fileDescriptor
                }
            }
            return ParcelFileDescriptor.open(ready, ParcelFileDescriptor.MODE_READ_ONLY)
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
