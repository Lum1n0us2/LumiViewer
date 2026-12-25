package io.github.lumi.viewer

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NestedArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    private val cache by lazy { temp.newFolder("cache") }

    private fun zip(vararg entries: Pair<String, ByteArray>, charset: Charset = Charsets.UTF_8): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes, charset).use { out ->
            for ((name, value) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(value)
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun file(data: ByteArray): File = temp.newFile().apply { writeBytes(data) }
    private fun page(name: String) = name to name.toByteArray()
    private fun assertClean() = assertEquals(emptyList<File>(), cache.listFiles()?.toList())

    @Test fun mixedPagesKeepEachVolumesOrderAndEncodingAndSkipHiddenBranches() {
        val two = zip(page("만화/10.png"), page("만화/2.jpg"), charset = Charset.forName("EUC-KR"))
        val ten = zip("book/1.zip" to zip(page("1.gif")), page("book/2.jpeg"))
        val book = file(zip("10.zip" to ten, "2.ZIP" to two, page("1.webp"), page("11.png"),
            ".1.zip" to two, "x/.meta/1.zip" to two, "__MACOSX/2.zip" to ten, "../escape.zip" to two))
        val expected = listOf("1.webp", "만화/2.jpg", "만화/10.png", "1.gif", "book/2.jpeg", "11.png")
        MediaArchive(book, cache).use { archive ->
            assertEquals(expected.size, archive.count)
            for (index in listOf(5, 1, 3, 2, 4, 0, 3))
                assertEquals(expected[index], archive.read(index).decodeToString())
            assertFalse(temp.root.resolve("escape.zip").exists())
            assertTrue(cache.listFiles()!!.all { it.extension == "tmp" })
        }
        assertClean()
    }

    @Test fun invalidAndEmptyVolumesDoNotHideLaterPages() {
        val book = file(zip("A.zip" to "invalid".toByteArray(),
            "B.zip" to zip(page("notes.txt")), "C.zip" to zip(page("1.png"))))
        MediaArchive(book, cache).use { archive ->
            assertEquals(1, archive.count)
            assertEquals("1.png", archive.read(0).decodeToString())
        }
        assertClean()
        val empty = file(zip("no-images.zip" to zip(page("readme"))))
        assertThrows(IOException::class.java) { MediaArchive(empty, cache) }
        assertClean()
    }

    @Test fun corruptInnerArchiveChecksumIsRejectedWithoutLosingItsSibling() {
        val bytes = zip("A.zip" to zip(page("1.png")), "B.zip" to zip(page("2.png")))
        val data = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        val pos = (0 until bytes.size - 4).first { data.getInt(it) == 0x02014b50 }
        data.putInt(pos + 16, data.getInt(pos + 16) xor 1)
        MediaArchive(file(bytes), cache).use {
            assertEquals(1, it.count)
            assertEquals("2.png", it.read(0).decodeToString())
        }
        assertClean()
    }

    @Test fun coverStopsAtFirstReadablePageAndDoesNotOpenLaterVolumes() {
        var deep = zip(page("late.png"))
        repeat(5) { deep = zip("too-deep.zip" to deep) }
        val book = file(zip("B.zip" to deep, "A.zip" to zip(page("10.jpg"), page("2.jpg"), page("1.jpg"))))
        val decoded = mutableListOf<String>()
        val cover = MediaArchive.cover(book, cache, {}) { data ->
            val name = data.decodeToString()
            decoded.add(name)
            if (name == "1.jpg") throw IOException("invalid image")
            name
        }
        assertEquals("2.jpg", cover)
        assertEquals(listOf("1.jpg", "2.jpg"), decoded)
        assertClean()
        assertThrows(IOException::class.java) { MediaArchive(book, cache) }
        assertClean()
    }

    @Test fun canceledCoverCopyReleasesPartialVolumes() {
        val book = file(zip("A.zip" to zip(page("1.png"))))
        assertThrows(InterruptedException::class.java) {
            MediaArchive.cover(book, cache, {
                if (cache.listFiles()!!.isNotEmpty()) throw InterruptedException()
            }) { fail("should cancel before decoding") }
        }
        assertClean()
    }

    @Test fun oversizedNestedPayloadIsRejectedBeforeCopying() {
        val bytes = zip("A.zip" to zip(page("1.png")))
        val data = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        val pos = (0 until bytes.size - 4).first { data.getInt(it) == 0x02014b50 }
        data.putInt(pos + 24, 0x90000000.toInt())
        val book = file(bytes)
        assertThrows(IOException::class.java) { MediaArchive(book, cache) }
        assertClean()
    }
}
