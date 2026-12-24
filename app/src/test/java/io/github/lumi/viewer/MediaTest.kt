package io.github.lumi.viewer

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaTest {
    @get:Rule val temp = TemporaryFolder()

    private fun archive(vararg names: String, charset: Charset = Charsets.UTF_8): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream(), charset).use { out ->
            names.forEach { name ->
                out.putNextEntry(ZipEntry(name))
                out.write(name.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }

    @Test fun readsSelectedNestedPagesInNumericOrderWithoutExtracting() {
        val file = archive(
            "book10/page1.png", "Book2/10.JPEG", "Book2/2.jpg", "Book2/01.WeBp",
            "Book2/99999999999999999999.gif", "__MACOSX/3.jpg", "Book2/._1.jpg", "notes.txt"
        )
        MediaArchive(file).use { book ->
            assertEquals(5, book.count)
            assertEquals("book10/page1.png", book.read(4).decodeToString())
            assertEquals("Book2/01.WeBp", book.read(0).decodeToString())
            assertEquals("Book2/2.jpg", book.read(1).decodeToString())
            assertEquals("Book2/10.JPEG", book.read(2).decodeToString())
            assertEquals("Book2/99999999999999999999.gif", book.read(3).decodeToString())
        }
        assertEquals(listOf(file), temp.root.listFiles()?.toList())
    }

    @Test fun acceptsLegacyKoreanNames() {
        MediaArchive(archive("만화/그림.jpg", charset = Charset.forName("EUC-KR"))).use {
            assertEquals("만화/그림.jpg", it.read(0).decodeToString())
        }
    }

    @Test fun archiveWithoutImagesIsRejected() {
        assertThrows(IOException::class.java) { MediaArchive(archive("README", "1.txt")) }
    }

    @Test fun refusesOversizedPageBeforeAllocationAndStillReadsOthers() {
        val file = archive("1.jpg", "2.jpg")
        val bytes = ByteBuffer.wrap(file.readBytes()).order(LITTLE_ENDIAN)
        val central = (0 until bytes.limit() - 4).first { bytes.getInt(it) == 0x02014b50 }
        bytes.putInt(central + 24, Int.MAX_VALUE)
        file.writeBytes(bytes.array())
        MediaArchive(file).use { book ->
            assertThrows(IOException::class.java) { book.read(0) }
            assertEquals("2.jpg", book.read(1).decodeToString())
        }
    }

    @Test fun boundsAllocationAndPreservesAspectRatio() {
        val (w, h) = renderSize(32000, 16000, 4096, 4096)
        assertTrue(w * h <= 6_005_000)
        assertEquals(2.0, w.toDouble() / h, 0.002)
        assertEquals(8192, renderSize(100, 50000, 1080, 1920).second)
        assertEquals(128 to 64, renderSize(128, 64, 1080, 1920))
        assertTrue(renderSize(612, 792, 1080, 1920, vector = true).first > 612)
    }
}
