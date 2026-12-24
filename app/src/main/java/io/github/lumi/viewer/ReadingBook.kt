package io.github.lumi.viewer

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

class ReadingBook(file: File, extension: String) : Closeable {
    private val source = when (extension.lowercase()) {
        "txt" -> TextSource(file)
        "epub" -> EpubSource(file)
        else -> throw IllegalArgumentException("지원하지 않는 문서 형식입니다.")
    }

    val count: Int get() = source.count

    @Synchronized
    fun chapter(index: Int): ReadingChapter {
        require(index in 0 until count)
        return source.chapter(index)
    }

    @Synchronized
    override fun close() = source.close()
}

internal interface ChapterSource : Closeable {
    val count: Int
    fun chapter(index: Int): ReadingChapter
}

private class TextSource(file: File) : ChapterSource {
    private val input = RandomAccessFile(file, "r")
    private val charset: Charset
    private val offsets: LongArray
    override val count get() = offsets.size - 1

    init {
        try {
            val bom = input.read() == 0xef && input.read() == 0xbb && input.read() == 0xbf
            val (encoding, index) = try {
                Charsets.UTF_8 to index(Charsets.UTF_8, if (bom) 3L else 0L)
            } catch (error: CharacterCodingException) {
                if (bom) throw error
                val korean = Charset.forName("EUC-KR")
                korean to index(korean, 0L)
            }
            charset = encoding
            offsets = index
            require(count > 0) { "빈 텍스트 파일입니다." }
        } catch (error: Throwable) {
            input.close()
            throw error
        }
    }

    // Keep byte offsets only. The decoder leaves any incomplete character for the next page.
    private fun index(encoding: Charset, start: Long): LongArray {
        val boundaries = mutableListOf(start)
        val end = input.length()
        val bytes = ByteBuffer.allocate(24 * 1024)
        val chars = CharBuffer.allocate(bytes.capacity())
        val decoder = encoding.newDecoder()
        var position = start
        while (position < end) {
            val length = minOf(end - position, bytes.capacity().toLong()).toInt()
            input.seek(position)
            input.readFully(bytes.array(), 0, length)
            bytes.clear()
            bytes.limit(length)
            chars.clear()
            val last = position + length == end
            val result = decoder.reset().decode(bytes, chars, last)
            if (result.isError) result.throwException()
            var consumed = bytes.position()
            check(consumed > 0)
            if (!last) {
                for (i in consumed - 1 downTo consumed * 3 / 4) {
                    if (bytes[i] == '\n'.code.toByte()) {
                        consumed = i + 1
                        break
                    }
                }
            }
            position += consumed
            boundaries.add(position)
        }
        return boundaries.toLongArray()
    }

    override fun chapter(index: Int): ReadingChapter {
        val bytes = ByteArray((offsets[index + 1] - offsets[index]).toInt())
        input.seek(offsets[index])
        input.readFully(bytes)
        return ReadingChapter(listOf(ReadingBlock.Text(String(bytes, charset))))
    }

    override fun close() = input.close()
}
