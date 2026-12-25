package io.github.lumi.viewer

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ZipEncodingTest {
    @get:Rule val temp = TemporaryFolder()
    private val cache by lazy { temp.newFolder("cache") }
    // The JDK's "CP949" alias selects IBM949, which cannot encode 똠.
    private val korean = Charset.forName("MS949")
    private val euc = Charset.forName("EUC-KR")
    private val japanese = Charset.forName("Shift_JIS")

    private fun zip(charset: Charset, vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes, charset).use { output ->
            for ((name, data) in entries) {
                output.putNextEntry(ZipEntry(name))
                output.write(data)
                output.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    // The payload is always UTF-8, independently of the entry name's encoding.
    private fun page(path: String) = path to path.toByteArray()
    private fun file(bytes: ByteArray) = temp.newFile().apply { writeBytes(bytes) }

    private fun checkPages(file: File, encoding: ZipEncoding, vararg paths: String) {
        MediaArchive(file, cacheDir = cache, encoding = encoding).use { book ->
            assertEquals(paths.size, book.count)
            for (i in paths.indices + 0) { // Reopen the first inner volume after switching volumes.
                assertEquals(encoding.name, paths[i].substringAfterLast('/'), book.imageName(i))
                assertArrayEquals(paths[i], paths[i].toByteArray(), book.read(i))
            }
        }
    }

    private fun checkBoth(charset: Charset, manual: ZipEncoding, vararg paths: String) {
        val archive = file(zip(charset, *paths.reversed().map(::page).toTypedArray()))
        checkPages(archive, ZipEncoding.AUTO, *paths)
        checkPages(archive, manual, *paths)
    }

    @Test fun koreanNamesKeepExtensionSyllablesDotsAndNumericOrder() {
        checkBoth(korean, ZipEncoding.CP949, "만화/똠방각하_2.jpg", "만화/똠방각하_10.jpg")
        checkBoth(euc, ZipEncoding.EUC_KR, "2023.01_002.사진_3.1.png", "2023.01_002.사진_3.10.png")
    }

    @Test fun identicalNameBytesRespectTheUtf8FlagAndAllowExplicitUtf8() {
        // C3 B9 is both EUC-KR 첫 and UTF-8 ù. Do not add other names as clues.
        val legacy = file(zip(euc, page("첫.jpg")))
        checkPages(legacy, ZipEncoding.AUTO, "첫.jpg")
        checkPages(legacy, ZipEncoding.EUC_KR, "첫.jpg")
        MediaArchive(legacy, encoding = ZipEncoding.UTF8).use {
            assertEquals("ù.jpg", it.imageName(0))
            assertArrayEquals("첫.jpg".toByteArray(), it.read(0))
        }
        checkBoth(Charsets.UTF_8, ZipEncoding.UTF8, "ù.jpg")
    }

    @Test fun japaneseNamesAreDecodedBeforeSeparatingDirectories() {
        // テスト also decodes as CP949, and 表 contains a trail byte of 0x5C.
        checkBoth(japanese, ZipEncoding.SHIFT_JIS, "テスト.jpg")
        checkBoth(japanese, ZipEncoding.SHIFT_JIS, "漫画/表紙_2.png", "漫画/表紙_10.png")
    }

    private fun checkWrongFlag(charset: Charset, manual: ZipEncoding, name: String) {
        val bytes = zip(charset, page(name))
        val data = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        // This fixture has one entry and a 22-byte end record without a comment.
        val central = data.getInt(bytes.size - 22 + 16)
        // Flip the UTF-8 bit in both the local and central headers.
        for (offset in listOf(6, central + 8)) {
            data.putShort(offset, (data.getShort(offset).toInt() xor 0x0800).toShort())
        }
        val original = file(bytes)
        checkPages(original, ZipEncoding.AUTO, name)
        checkPages(original, manual, name)
        assertArrayEquals(bytes, original.readBytes())
    }

    @Test fun incorrectUtf8FlagsCanBeReadWithoutChangingTheOriginal() {
        checkWrongFlag(korean, ZipEncoding.CP949, "똠방각하.jpg")
        checkWrongFlag(Charsets.UTF_8, ZipEncoding.UTF8, "여름 사진_01.jpg")
    }

    @Test fun mixedNamesInOneVolumeStillPointToTheirOwnPayloads() {
        // ISO-8859-1 carries the original bytes through the single-charset writer.
        fun raw(name: String, charset: Charset) =
            name.toByteArray(charset).toString(Charsets.ISO_8859_1) to name.toByteArray()
        val archive = file(zip(Charsets.ISO_8859_1,
            raw("3_여름.jpg", Charsets.UTF_8), raw("2_テスト.png", japanese), raw("1_똠.jpg", korean)))
        checkPages(archive, ZipEncoding.AUTO, "1_똠.jpg", "2_テスト.png", "3_여름.jpg")
    }

    @Test fun identicalDecodedNamesStillReadTwoSeparatePictures() {
        val name = "여름.png"
        fun raw(charset: Charset) = name.toByteArray(charset).toString(Charsets.ISO_8859_1)
        val original = file(zip(Charsets.ISO_8859_1,
            raw(korean) to byteArrayOf(1), raw(Charsets.UTF_8) to byteArrayOf(2)))
        MediaArchive(original).use {
            assertEquals(listOf(name, name), List(it.count, it::imageName))
            assertArrayEquals(byteArrayOf(2), it.read(1))
            assertArrayEquals(byteArrayOf(1), it.read(0))
        }
    }

    @Test fun unicodePathRequiresMatchingChecksumAndManualChoiceCanOverrideIt() {
        val name = "summer.png"
        val unicode = "여름.png"
        fun withExtra(crc: Int): File {
            val text = unicode.toByteArray()
            val field = ByteBuffer.allocate(9 + text.size).order(LITTLE_ENDIAN)
                .putShort(0x7075).putShort((text.size + 5).toShort()).put(1).putInt(crc).put(text)
            val data = ByteArrayOutputStream()
            ZipOutputStream(data, Charsets.ISO_8859_1).use { output ->
                output.putNextEntry(ZipEntry(name).apply { extra = field.array() })
                output.write(1)
            }
            return file(data.toByteArray())
        }
        val valid = withExtra(CRC32().apply { update(name.toByteArray()) }.value.toInt())
        MediaArchive(valid).use { assertEquals(unicode, it.imageName(0)) }
        MediaArchive(valid, encoding = ZipEncoding.UTF8).use { assertEquals(name, it.imageName(0)) }
        MediaArchive(withExtra(0)).use { assertEquals(name, it.imageName(0)) }
    }

    @Test fun coverAndBookFollowTheSameEncodingAndKeepTheOriginalBytes() {
        val book = file(zip(korean, page("첫.jpg"), page("가.jpg")))
        for (encoding in listOf(ZipEncoding.AUTO, ZipEncoding.CP949, ZipEncoding.UTF8)) {
            val first = MediaArchive.cover(book, cache, {}, encoding) { it }
            assertArrayEquals((if (encoding == ZipEncoding.UTF8) "첫.jpg" else "가.jpg").toByteArray(), first)
            MediaArchive(book, encoding = encoding).use { assertArrayEquals(first, it.read(0)) }
        }
    }

    @Test fun nestedVolumesChooseTheirOwnEncodingAndReopenWithTheSameNames() {
        val archive = file(zip(Charsets.UTF_8,
            "10.zip" to zip(euc, page("첫.jpg")),
            "2.zip" to zip(japanese, page("漫画/表紙.png")),
            "1.zip" to zip(korean, page("똠방각하.jpg")),
            "11.zip" to zip(Charsets.UTF_8, page("ù.jpg"))))
        checkPages(archive, ZipEncoding.AUTO, "똠방각하.jpg", "漫画/表紙.png", "첫.jpg", "ù.jpg")
    }
}
