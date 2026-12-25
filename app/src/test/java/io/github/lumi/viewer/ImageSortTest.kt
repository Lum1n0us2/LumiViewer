package io.github.lumi.viewer

import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Column
import android.provider.DocumentsProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageSortTest {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val names = listOf("1.PNG", "2.jpg", "10.png", "11.GIF")
    private val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.CYAN)
    private val sizes = listOf(3072, 1024, 2048, 3072)
    private val times = listOf(3, 4, 1, 1).map { 1_700_000_000_000L + it * 60_000L }
    private val orders = mapOf(
        ImageOrder.MODIFIED_ASCENDING to listOf(2, 3, 0, 1),
        ImageOrder.MODIFIED_DESCENDING to listOf(1, 0, 2, 3),
        ImageOrder.SIZE_ASCENDING to listOf(1, 2, 0, 3),
        ImageOrder.SIZE_DESCENDING to listOf(0, 3, 2, 1),
        ImageOrder.EXTENSION_ASCENDING to listOf(3, 1, 0, 2),
        ImageOrder.EXTENSION_DESCENDING to listOf(0, 2, 1, 3),
        ImageOrder.DESCENDING to listOf(3, 2, 1, 0),
        ImageOrder.ASCENDING to listOf(0, 1, 2, 3)
    )

    @Before fun mount() {
        mountTestVolume(files.root)
        setAccess(true)
    }

    private fun Document.sources() = (0 until count).map { sourceIndex(it) }

    @Test fun askingThenReorderingKeepsTheTappedImageAndUsesTheOriginalDirectorySnapshot() {
        for (i in names.indices) {
            val file = files.newFile(names[i])
            file.writeBytes(ByteArray(sizes[i]))
            assertTrue(file.setLastModified(times[i]))
        }
        val uri = Uri.parse("lumi://primary/2.jpg")
        Document(app, uri).use { book ->
            book.open(Uri.parse("lumi://primary"), ImageOrder.ASK)
            assertEquals(names.indices.toList(), book.sources())
            assertEquals(1, book.initialIndex(null))
            files.root.resolve("1.PNG").writeBytes(byteArrayOf(0))
            for ((order, expected) in orders) {
                book.applyImageOrder(order, 42L)
                assertEquals(order.name, expected, book.sources())
                assertEquals(expected.indexOf(1), book.initialIndex(null))
                assertEquals(uri, book.imageAt(book.initialIndex(null))?.uri)
                assertEquals(names[expected.first()], book.pageName(0, showInnerName = true))
            }
            book.applyImageOrder(ImageOrder.RANDOM, 42L)
            val shuffled = book.sources()
            assertEquals(1, shuffled.first())
            assertEquals(names.indices.toList(), shuffled.sorted())
            book.applyImageOrder(ImageOrder.SIZE_DESCENDING, 42L)
            book.applyImageOrder(ImageOrder.RANDOM, 42L)
            assertEquals(shuffled, book.sources())
            assertEquals(0, book.initialIndex(null))
        }
    }

    private fun image(index: Int): ByteArray {
        val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        image.eraseColor(colors[index])
        val data = ByteArrayOutputStream()
        check(image.compress(Bitmap.CompressFormat.PNG, 100, data))
        // Keep the uncompressed entry size independent from its PNG and ZIP compression.
        return data.toByteArray().copyOf(sizes[index])
    }

    private fun zip(vararg pages: Int, inner: ByteArray? = null): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for (i in pages) {
                zip.putNextEntry(ZipEntry(names[i]).apply { time = times[i] })
                zip.write(image(i))
                zip.closeEntry()
            }
            if (inner != null) {
                zip.putNextEntry(ZipEntry("2.zip"))
                zip.write(inner)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun nestedZipSortsAllImagesTogetherAndRestoresTheCanonicalPageAcrossOrders() {
        val archive = files.newFile("book.zip")
        archive.writeBytes(zip(3, 0, inner = zip(2, 1)))
        val uri = Uri.parse("lumi://primary/book.zip")
        val recent = Recent(uri, "book.zip", "zip", 0, names.size, 0f)
        Document(app, uri).use { book ->
            book.open(order = ImageOrder.ASK)
            assertEquals(names.indices.toList(), book.sources())
            for ((order, expected) in orders) {
                book.applyImageOrder(order, 42L)
                assertEquals(order.name, expected, book.sources())
                assertEquals(0, book.initialIndex(null))
                for ((position, source) in expected.withIndex()) {
                    assertEquals(position, book.initialIndex(recent.copy(index = source)))
                    assertEquals(names[source], book.pageName(position, showInnerName = true))
                    assertEquals("book.zip", book.pageName(position, showInnerName = false))
                    val page = book.renderImage(position, 16, 16, 1, software = true) as BitmapDrawable
                    assertEquals(colors[source], page.bitmap.getPixel(8, 8))
                }
            }
            book.applyImageOrder(ImageOrder.RANDOM, 42L)
            for (i in names.indices) assertEquals(names[book.sourceIndex(i)], book.pageName(i, showInnerName = true))
        }
        Document(app, uri).use { book ->
            book.open(order = ImageOrder.SIZE_ASCENDING)
            assertEquals(2, book.initialIndex(recent))
            assertEquals(3, book.initialIndex(recent.copy(index = 99)))
        }
        assertArrayEquals(image(0), MediaArchive.cover(archive, app.cacheDir, {}) { it })
    }

    @Test fun linkedImagesKeepUnknownFieldsLastInBothDirectionsWithoutRequerying() {
        val tree = DocumentsContract.buildTreeDocumentUri("lumi.imageorders", "books")
        val provider = Images(files.newFile("selected.jpg").apply { writeBytes(image(1)) })
        provider.attachInfo(app, ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        ShadowContentResolver.registerProviderInternal(tree.authority, provider)
        ShadowStatFs.registerStats(app.cacheDir, 100_000, 90_000, 80_000)
        val folder = Library(app).connect(tree)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "selected")
        try {
            Document(app, uri).use { book ->
                book.open(folder.uri, ImageOrder.ASK)
                fun checkOrder(order: ImageOrder, vararg expected: Int) {
                    book.applyImageOrder(order, 12L)
                    assertEquals(order.name, expected.toList(), book.sources())
                    assertEquals(uri, book.imageAt(book.initialIndex(null))?.uri)
                }
                checkOrder(ImageOrder.SIZE_ASCENDING, 2, 1, 0, 3)
                checkOrder(ImageOrder.SIZE_DESCENDING, 1, 2, 0, 3)
                checkOrder(ImageOrder.MODIFIED_ASCENDING, 1, 2, 0, 3)
                checkOrder(ImageOrder.MODIFIED_DESCENDING, 2, 1, 0, 3)
                checkOrder(ImageOrder.EXTENSION_ASCENDING, 1, 0, 2, 3)
                checkOrder(ImageOrder.EXTENSION_DESCENDING, 0, 1, 2, 3)
                assertEquals(1, provider.listings)
                assertEquals(1, provider.opens)
            }
        } finally {
            ShadowStatFs.unregisterStats(app.cacheDir)
        }
    }

    private class Images(private val file: File) : DocumentsProvider() {
        var listings = 0
        var opens = 0
        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(arrayOf("root_id"))
        override fun isChildDocument(parentDocumentId: String, documentId: String) = parentDocumentId == "books"
        override fun queryDocument(documentId: String, projection: Array<out String>?) =
            MatrixCursor(arrayOf(Column.COLUMN_DISPLAY_NAME, Column.COLUMN_MIME_TYPE)).apply {
                if (documentId == "books") addRow(arrayOf("책", Column.MIME_TYPE_DIR))
                else addRow(arrayOf("2.jpg", "image/jpeg"))
            }
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?,
            sortOrder: String?) = MatrixCursor(arrayOf(Column.COLUMN_DOCUMENT_ID, Column.COLUMN_DISPLAY_NAME,
            Column.COLUMN_MIME_TYPE, Column.COLUMN_SIZE, Column.COLUMN_LAST_MODIFIED)).apply {
            listings++
            addRow(arrayOf("last", "10", "image/png", null, 0))
            addRow(arrayOf("selected", "2.jpg", "image/jpeg", Long.MAX_VALUE, 1000L))
            addRow(arrayOf("first", "1.PNG", "image/png", null, null))
            addRow(arrayOf("other", "3", "image/png", 0, Long.MAX_VALUE))
        }
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            opens++
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }

    @Test fun pageOnlyMediaKeepConstantSpaceMappingsWhenThereAreNoImageFields() {
        val count = Int.MAX_VALUE
        for (order in orders.keys) {
            val sequence = ImageSequence(count, order, 42L, null, null)
            val source = if (order == ImageOrder.DESCENDING) count - 4 else 3
            assertEquals(source, sequence.sourceIndex(3))
            assertEquals(3, sequence.initialIndex(source))
        }
    }
}
