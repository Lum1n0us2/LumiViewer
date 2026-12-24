package io.github.lumi.viewer

import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

internal val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif")

internal class MediaArchive(file: File) : Closeable {
    private val zip: ZipFile
    private val pages: List<ZipEntry>
    val count get() = pages.size

    init {
        val index = try {
            open(file, Charsets.UTF_8)
        } catch (_: ZipException) {
            open(file, Charset.forName("EUC-KR"))
        } catch (_: IllegalArgumentException) {
            open(file, Charset.forName("EUC-KR"))
        }
        zip = index.first
        pages = index.second
    }

    fun read(index: Int): ByteArray {
        val entry = pages[index]
        val limit = minOf(48L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 4)
        if (entry.size !in 1..limit) throw IOException("이미지 크기가 읽을 수 있는 범위를 벗어났습니다.")
        val data = ByteArray(entry.size.toInt())
        DataInputStream(zip.getInputStream(entry)).use { stream ->
            stream.readFully(data)
            if (stream.read() != -1) throw IOException("ZIP에 기록된 이미지 크기가 다릅니다.")
        }
        if (CRC32().apply { update(data) }.value != entry.crc) {
            throw IOException("ZIP 안의 이미지가 손상되었습니다.")
        }
        return data
    }

    override fun close() = zip.close()

    private fun open(file: File, charset: Charset): Pair<ZipFile, List<ZipEntry>> {
        val archive = ZipFile(file, charset)
        try {
            if (archive.size() > 50_000) throw IOException("ZIP에 파일이 너무 많습니다.")
            val images = archive.entries().asSequence().filter { entry ->
                !entry.isDirectory && entry.name.substringAfterLast('.', "").lowercase() in imageExtensions &&
                    entry.name.split('/', '\\').none { it.startsWith('.') || it == "__MACOSX" }
            }.sortedWith { a, b -> comparePaths(a.name, b.name) }.toList()
            if (images.isEmpty()) throw IOException("ZIP 안에 지원하는 이미지가 없습니다.")
            return archive to images
        } catch (e: Exception) {
            archive.close()
            throw e
        }
    }
}

// Compare digit runs as strings so even filenames longer than a Long sort correctly.
internal fun comparePaths(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i] in '0'..'9' && b[j] in '0'..'9') {
            val startA = i
            val startB = j
            while (i < a.length && a[i] in '0'..'9') i++
            while (j < b.length && b[j] in '0'..'9') j++
            val n = a.substring(startA, i).trimStart('0')
            val m = b.substring(startB, j).trimStart('0')
            if (n.length != m.length) return n.length - m.length
            if (n != m) return n.compareTo(m)
            if (i - startA != j - startB) return (i - startA) - (j - startB)
        } else {
            val order = a[i++].uppercaseChar().compareTo(b[j++].uppercaseChar())
            if (order != 0) return order
        }
    }
    return (a.length - i) - (b.length - j)
}
