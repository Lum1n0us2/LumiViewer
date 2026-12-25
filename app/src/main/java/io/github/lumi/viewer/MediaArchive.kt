package io.github.lumi.viewer

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile

internal val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif")
internal const val ZIP_PREVIEW_BYTES = 256L * 1024 * 1024

private class NamedEntry(val source: ZipArchiveEntry, val name: String, val id: String)

internal class MediaArchive(
    private val file: File,
    cacheDir: File? = null,
    encoding: ZipEncoding = ZipEncoding.AUTO
) : Closeable {
    private class Page(val volume: File, val entry: NamedEntry)
    private val pages = ArrayList<Page>()
    private val sourcesById = HashMap<String, Int>()
    private val scan = ArchiveScan(file, cacheDir, encoding)
    private var current: ZipFile? = null
    private var currentFile: File? = null
    private var closed = false
    val count get() = pages.size

    fun imageName(index: Int): String =
        pages[index].entry.name.substringAfterLast('/').substringAfterLast('\\')

    fun imageId(index: Int) = pages[index].entry.id

    fun indexOf(id: String) = sourcesById[id]

    fun sortedIndices(order: ImageOrder): IntArray? = order.sortedIndices(
        pages, { it.entry.name }, { it.entry.source.time }, { it.entry.source.size }
    )

    init {
        try {
            scan.visit { volume, _, entry ->
                sourcesById.putIfAbsent(entry.id, pages.size)
                pages.add(Page(volume, entry))
                false
            }
            if (pages.isEmpty()) throw IOException("ZIP 안에 지원하는 이미지가 없습니다.")
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun read(index: Int): ByteArray {
        if (closed) throw IOException("파일이 닫혔습니다.")
        val page = pages[index]
        val zip = if (page.volume == file) scan.root else nestedVolume(page.volume)
        return zip.imageBytes(page.entry.source, 48L * 1024 * 1024, ::checkThread)
    }

    private fun nestedVolume(volume: File): ZipFile {
        // Keep just the current inner volume open between page turns.
        current?.let {
            if (currentFile == volume) return it
            it.close()
            current = null
        }
        return openZip(volume).also {
            currentFile = volume
            current = it
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            current?.close()
        } finally {
            scan.close()
        }
    }

    companion object {
        // A cover follows the same traversal as the reader but stops before later volumes.
        fun <T : Any> cover(
            file: File, cacheDir: File, check: () -> Unit,
            encoding: ZipEncoding = ZipEncoding.AUTO, decode: (ByteArray) -> T?
        ): T? {
            var attempts = 0
            var result: T? = null
            check()
            ArchiveScan(file, cacheDir, encoding, ZIP_PREVIEW_BYTES, check).use { scan ->
                scan.visit { _, zip, entry ->
                    attempts++
                    result = try {
                        decode(zip.imageBytes(entry.source, 16L * 1024 * 1024, check))
                    } catch (e: Exception) {
                        if (e is InterruptedException) throw e
                        check()
                        null
                    }
                    check()
                    result != null || attempts >= 4
                }
            }
            return result
        }
    }
}

private fun checkThread() {
    if (Thread.currentThread().isInterrupted) throw InterruptedException()
}

// Keep the raw name and read by entry offset. A decoded name is never a
// lookup key, so two names decoding to the same text cannot swap pages.
private fun openZip(file: File): ZipFile = ZipFile.builder()
    .setSeekableByteChannel(file.inputStream().channel)
    .setCharset(Charsets.ISO_8859_1)
    .setUseUnicodeExtraFields(false)
    .setIgnoreLocalFileHeader(true)
    .get()

// Traverse in natural order at each level so A.zip's pages stay together.
// Bound work across the entire tree, not separately for every inner archive.
private class ArchiveScan(
    private val rootFile: File,
    private val cacheDir: File?,
    encoding: ZipEncoding,
    private var remainingBytes: Long = 2L * 1024 * 1024 * 1024,
    private val check: () -> Unit = ::checkThread
) : Closeable {
    private val names = ZipNames(encoding)
    private val temporary = mutableListOf<File>()
    private var remainingEntries = 50_000
    private val buffer by lazy { ByteArray(64 * 1024) }
    val root = openZip(rootFile)

    fun visit(page: (File, ZipFile, NamedEntry) -> Boolean) = visit(rootFile, root, 0, "", page)

    private fun visit(
        file: File, zip: ZipFile, depth: Int, prefix: String, page: (File, ZipFile, NamedEntry) -> Boolean
    ): Boolean {
        check()
        val entries = zip.entries.asSequence().mapNotNull { entry ->
            check()
            if (--remainingEntries < 0) throw IOException("ZIP에 파일이 너무 많습니다.")
            // Only the same two methods supported by Android's ZIP reader.
            if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) return@mapNotNull null
            val name = names.name(entry)
            val ext = name.substringAfterLast('.', "").lowercase()
            if (entry.isDirectory || (ext != "zip" && ext !in imageExtensions) ||
                name.split('/', '\\').any { it.startsWith('.') || it == "__MACOSX" }) return@mapNotNull null
            // Header offsets identify the same image even when the selected
            // encoding reorders pages or whole nested volumes.
            NamedEntry(entry, name, prefix + entry.localHeaderOffset)
        }.sortedWith { a, b -> comparePaths(a.name, b.name) }
        for (entry in entries) {
            check()
            if (!entry.name.endsWith(".zip", ignoreCase = true)) {
                if (page(file, zip, entry)) return true
                continue
            }
            if (depth >= 4 || temporary.size >= 512) throw IOException("중첩 ZIP의 단계나 개수가 너무 많습니다.")
            val child = cacheVolume(zip, entry.source) ?: continue
            // A damaged inner ZIP must not hide the next volume.
            val nested = try {
                openZip(child)
            } catch (_: IOException) {
                continue
            } catch (_: IllegalArgumentException) {
                continue
            }
            nested.use { if (visit(child, it, depth + 1, entry.id + "/", page)) return true }
        }
        return false
    }

    // ZipFile needs a seekable source. Cache the inner ZIP itself under a
    // generated private name. Never write an entry path or an image to disk.
    private fun cacheVolume(zip: ZipFile, entry: ZipArchiveEntry): File? {
        if (entry.size <= 0) return null
        if (entry.size > remainingBytes) throw IOException("중첩 ZIP의 전체 크기가 너무 큽니다.")
        remainingBytes -= entry.size
        val temp = VolumeCache.create(cacheDir)
        temporary.add(temp)
        // Previews and books should never evict other apps' caches to make room.
        @Suppress("UsableSpace")
        val free = temp.usableSpace
        if (entry.size > free - 32L * 1024 * 1024) {
            throw IOException("중첩 ZIP을 임시로 저장할 공간이 부족합니다.")
        }
        try {
            temp.outputStream().use { output ->
                zip.getInputStream(entry).use { input ->
                    val crc = CRC32()
                    var copied = 0L
                    while (true) {
                        check()
                        val n = input.read(buffer)
                        if (n < 0) break
                        copied += n
                        if (copied > entry.size) return null
                        crc.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                    if (copied != entry.size || crc.value != entry.crc) return null
                }
            }
        } catch (_: ZipException) {
            return null
        } catch (_: EOFException) {
            return null
        }
        return temp
    }

    override fun close() {
        try {
            root.close()
        } finally {
            temporary.forEach { it.delete() }
            temporary.clear()
        }
    }
}

private object VolumeCache {
    private const val PREFIX = "lumi-volume-"
    private var initialized = false

    @Synchronized fun create(directory: File?): File {
        // A process killed mid-read cannot run close(). Reclaim only our
        // private files once, before any other scan in this process starts.
        if (directory != null && !initialized) {
            directory.listFiles { _, name -> name.startsWith(PREFIX) && name.endsWith(".tmp") }
                ?.forEach { it.delete() }
            initialized = true
        }
        return File.createTempFile(PREFIX, ".tmp", directory)
    }
}

private fun ZipFile.imageBytes(entry: ZipArchiveEntry, limit: Long, check: () -> Unit): ByteArray {
    if (entry.size !in 1..minOf(limit, Runtime.getRuntime().maxMemory() / 4))
        throw IOException("이미지 크기가 읽을 수 있는 범위를 벗어났습니다.")
    val data = ByteArray(entry.size.toInt())
    getInputStream(entry).use { input ->
        var offset = 0
        while (offset < data.size) {
            check()
            val n = input.read(data, offset, minOf(64 * 1024, data.size - offset))
            if (n < 0) throw ZipException("ZIP 안의 이미지가 손상되었습니다.")
            offset += n
        }
        if (input.read() != -1) throw ZipException("ZIP에 기록된 이미지 크기가 다릅니다.")
    }
    if (CRC32().apply { update(data) }.value != entry.crc)
        throw ZipException("ZIP 안의 이미지가 손상되었습니다.")
    return data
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
