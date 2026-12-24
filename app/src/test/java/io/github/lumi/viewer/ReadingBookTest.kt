package io.github.lumi.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReadingBookTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun unicodeTextRetainsWordBoundariesAndSkipsBom() {
        val content = "a".repeat(24 * 1024 - 1) + "한글𠀀 ".repeat(6000) + "\r\n끝"
        val file = folder.newFile().apply { writeText("\uFEFF$content") }
        ReadingBook(file, "txt").use {
            assertTrue(it.count > 2)
            assertEquals(content, it.allText())
        }
    }

    @Test fun koreanTextAfterAnAsciiOnlyPageIsDecodedAsEucKr() {
        val content = "a".repeat(24 * 1024 + 1) + "서울에서 부산까지\n".repeat(5000)
        val file = folder.newFile().apply { writeText(content, Charset.forName("EUC-KR")) }
        ReadingBook(file, "TXT").use {
            assertTrue(it.count > 2)
            assertEquals(content, it.allText())
        }
    }

    @Test fun emptyFileHasNoReadablePages() {
        assertThrows(IllegalArgumentException::class.java) { ReadingBook(folder.newFile(), "txt") }
    }

    @Test fun spineControlsOrderAndBookContentIsInert() {
        val file = epub(
            folder.newFile(),
            """
                <h1>첫 장</h1><p>고양이 &amp; <b>강아지</b></p>
                <script>alert(1)</script><style>p{color:red}</style><p hidden>숨김</p>
                <img src="https://example.invalid/cover.jpg" alt="표지">
            """.trimIndent()
        )
        ReadingBook(file, "epub").use {
            assertEquals(2, it.count)
            assertEquals("두 번째 장", it.chapter(1).text().value)
            val chapter = it.chapter(0).text()
            assertEquals("첫 장\n고양이 & 강아지\n표지", chapter.value)
            assertEquals(listOf("h1", "b"), chapter.styles.map { style -> style.tag })
        }
    }

    @Test fun oversizedCompressedChapterIsRefusedBeforeReading() {
        ReadingBook(epub(folder.newFile(), "x".repeat(1024 * 1024)), "epub").use {
            assertThrows(IllegalArgumentException::class.java) { it.chapter(0) }
            assertEquals("두 번째 장", it.chapter(1).text().value)
        }
    }

    private fun ReadingBook.allText() = (0 until count).joinToString("") { chapter(it).text().value }
    private fun ReadingChapter.text() = blocks.single() as ReadingBlock.Text
}

internal fun epub(file: File, first: String, image: ByteArray? = null): File {
    ZipOutputStream(file.outputStream()).use { out ->
        fun add(path: String, content: ByteArray) {
            out.putNextEntry(ZipEntry(path))
            out.write(content)
            out.closeEntry()
        }
        fun xml(path: String, text: String) = add(path, text.toByteArray())
        xml("META-INF/container.xml", """
            <container><rootfiles>
                <rootfile full-path="OPS/package.opf" media-type="application/oebps-package+xml"/>
            </rootfiles></container>
        """)
        xml("OPS/package.opf", """
            <opf:package xmlns:opf="http://www.idpf.org/2007/opf">
                <opf:manifest>
                    <opf:item id="two" href="two.xhtml" media-type="application/xhtml+xml" />
                    <opf:item id="one" href="text/part%201.xhtml#start" media-type="application/xhtml+xml" />
                </opf:manifest>
                <opf:spine><opf:itemref idref="one"/><opf:itemref idref="two"/></opf:spine>
            </opf:package>
        """)
        xml("OPS/two.xhtml", "<html><body><p>두 번째 장</p></body></html>")
        xml("OPS/text/part 1.xhtml", "<html><body>$first</body></html>")
        if (image != null) add("OPS/cover.jpg", image)
    }
    return file
}
