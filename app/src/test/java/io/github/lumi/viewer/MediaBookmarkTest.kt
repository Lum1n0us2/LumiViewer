package io.github.lumi.viewer

import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaBookmarkTest {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val folder = Uri.parse("lumi://primary")
    private fun uri(name: String) = Uri.withAppendedPath(folder, name)

    @Before fun mount() {
        mountTestVolume(files.root)
        setAccess(true)
    }

    @Test fun folderBookmarksFollowUrisThroughInsertionsSortsAndNewShuffleAnchors() {
        for (i in 1..6) files.newFile("$i.png").writeBytes(ByteArray(8 - i))
        val saved = Document(app, uri("4.png")).use { book ->
            book.open(folder, ImageOrder.RANDOM, seed = 38L)
            assertTrue(book.imageGroup)
            assertEquals(book.uri, book.imageAt(0)?.uri)
            List(book.count) { book.sourceIndex(it) to checkNotNull(book.imageAt(it)).uri }
        }
        files.newFile("0.jpg")
        assertTrue(files.root.resolve("5.png").delete())
        Document(app, uri("2.png")).use { book ->
            book.open(folder, ImageOrder.ASK)
            for (order in ImageOrder.entries) {
                book.applyImageOrder(order, 99L)
                for ((source, image) in saved) {
                    val position = book.bookmarkIndex(source, null, image)
                    if (image == uri("5.png")) assertNull(position)
                    else assertEquals(order.name, image, book.imageAt(checkNotNull(position))?.uri)
                }
                assertEquals(book.uri, book.imageAt(book.initialIndex(null))?.uri)
            }
        }
    }

    @Test fun aStandaloneImageHasOneValidSourceAndNoSiblingGroup() {
        files.newFile("only.png")
        Document(app, uri("only.png")).use { book ->
            book.open()
            assertFalse(book.imageGroup)
            assertEquals(0, book.bookmarkIndex(0, null, null))
            assertNull(book.bookmarkIndex(1, null, null))
            assertNull(book.bookmarkIndex(0, null, uri("lost.png")))
            assertNull(book.bookmarkIndex(0, "0", null))
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes, charset("MS949")).use { output ->
            for ((name, data) in entries) {
                output.putNextEntry(ZipEntry(name))
                output.write(data)
                output.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun nestedVolumesWithRepeatedNamesResolveByIdAfterEncodingAndOrderChanges() {
        // Reinterpreting the raw bytes for 첫 as UTF-8 moves that volume ahead of 가.
        val a = zip("1.png" to ByteArray(4), "2.jpg" to ByteArray(2))
        val b = zip("1.png" to ByteArray(3), "2.jpg" to ByteArray(1))
        files.newFile("book.zip").writeBytes(zip("첫.zip" to b, "가.zip" to a))
        val uri = uri("book.zip")
        app.settings.edit().putString(ZIP_ENCODING, ZipEncoding.CP949.name).apply()
        val saved = Document(app, uri).use { book ->
            book.open()
            assertFalse(book.imageGroup)
            List(book.count) { checkNotNull(book.zipId(it)) }
        }
        assertEquals(4, saved.distinct().size)
        app.settings.edit().putString(ZIP_ENCODING, ZipEncoding.UTF8.name).apply()
        Document(app, uri).use { book ->
            book.open()
            assertEquals(2, book.bookmarkIndex(0, saved.first(), null))
            for (order in ImageOrder.entries) {
                book.applyImageOrder(order, 17L)
                for ((source, id) in saved.withIndex()) {
                    val display = checkNotNull(book.bookmarkIndex(source, id, null))
                    assertEquals(order.name, id, book.zipId(display))
                }
                assertNull(book.bookmarkIndex(0, "missing", null))
            }
            val recent = Recent(uri, "book.zip", "zip", 2, saved.size, 0f, zipId = saved[2])
            book.applyImageOrder(ImageOrder.RANDOM, 19L)
            assertEquals(0, book.initialIndex(recent))
            book.applyImageOrder(ImageOrder.ASCENDING, 19L)
            assertEquals(0, book.initialIndex(recent))
            assertEquals(2, book.initialIndex(recent.copy(zipId = "missing")))
        }
    }

    @Test fun shuffleInverseHandlesTheSelectedPageAndIncompleteLastGroup() {
        for (count in listOf(1, 31, 65_536, 65_537, 131_079)) {
            val shuffle = ShuffledPages(count, 879L, count - 1)
            assertEquals(count - 1, shuffle[0])
            for (i in 0 until count) assertEquals(i, shuffle.indexOf(shuffle[i]))
        }
    }

    // Exercise Document's PDF path without allocating or rendering billions of pages.
    @Implements(PdfRenderer::class)
    class HugePdf {
        @Implementation fun __constructor__(file: ParcelFileDescriptor) = file.close()
        @Implementation fun getPageCount() = Int.MAX_VALUE
        @Implementation fun close() = Unit
    }

    @Test @Config(shadows = [HugePdf::class])
    fun pdfBookmarksUseSourcePageNumbersWithoutAPerPageTable() {
        files.newFile("huge.pdf")
        Document(app, uri("huge.pdf")).use { book ->
            book.open()
            assertEquals(Int.MAX_VALUE, book.count)
            for (order in listOf(ImageOrder.ASCENDING, ImageOrder.DESCENDING, ImageOrder.RANDOM)) {
                book.applyImageOrder(order, 81L)
                for (source in listOf(0, 1, 65_536, Int.MAX_VALUE - 2, Int.MAX_VALUE - 1)) {
                    val display = checkNotNull(book.bookmarkIndex(source, null, null))
                    assertEquals(source, book.sourceIndex(display))
                }
                assertNull(book.bookmarkIndex(-1, null, null))
                assertNull(book.bookmarkIndex(book.count, null, null))
            }
        }
    }
}
