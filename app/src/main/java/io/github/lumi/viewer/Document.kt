package io.github.lumi.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlin.random.Random

internal class OpenError(val messageId: Int) : IOException()

internal const val IMAGE_FOLDER = "imageFolder"

internal enum class ImageOrder { RANDOM, ASCENDING, DESCENDING }

// Shuffle the whole book for ordinary files. For very large PDFs, interleave
// shuffled groups instead, bounding the extra memory regardless of page count.
internal class ShuffledPages(private val count: Int, seed: Long, private val selected: Int?) {
    private val random = Random(seed)
    private val groupSize = minOf(count, 65_536)
    private val fullGroups = count / groupSize
    private fun permutation(size: Int) = IntArray(size) { it }.apply { shuffle(random) }
    private val groups = permutation(fullGroups)
    private val pages = permutation(groupSize)
    private val tail = permutation(count % groupSize)
    // An incomplete last group must have a chance to appear at the start, too.
    private val start = if (tail.isEmpty()) 0 else random.nextInt(count)
    private val first = pageAt(0)

    private fun pageAt(index: Int): Int {
        val slot = ((start.toLong() + index) % count).toInt()
        val group = slot / groupSize
        val position = slot % groupSize
        return if (group < fullGroups) pages[position] * fullGroups + groups[group]
            else fullGroups * groupSize + tail[position]
    }

    operator fun get(index: Int): Int {
        // Swap the chosen folder image into first place without dropping a page.
        val page = pageAt(index)
        return when {
            selected == null -> page
            index == 0 -> selected
            page == selected -> first
            else -> page
        }
    }
}

internal class Document(private val context: Context, val uri: Uri) : Closeable {
    private var descriptor: ParcelFileDescriptor? = null
    private var temporary: File? = null
    var media: MediaBook? = null
        private set
    var reading: ReadingBook? = null
        private set
    lateinit var name: String
        private set
    lateinit var format: String
        private set
    private var images = emptyList<LibraryEntry>()
    private var order = ImageOrder.ASCENDING
    private var shuffle: ShuffledPages? = null
    val count get() = if (images.isNotEmpty()) images.size else media?.count ?: checkNotNull(reading).count

    fun open(folder: Uri? = null, order: ImageOrder = ImageOrder.ASCENDING, seed: Long = Random.nextLong()) {
        val file = if (uri.scheme == "lumi") {
            val local = SharedStorage.file(context, uri)
            name = local.name
            format = formatFor(name, null) ?: throw OpenError(R.string.unsupported)
            local
        } else openProviderFile()
        when (format) {
            "txt", "epub" -> reading = ReadingBook(file, format)
            else -> media = MediaBook(file, format, context.resources, context.cacheDir)
        }
        if (media == null) return
        this.order = order
        if (folder != null && format in imageExtensions) {
            // A provider may allow opening this image but deny enumerating its parent.
            val entries = try {
                if (folder.scheme == "lumi") SharedStorage.list(context, folder) else Library(context).list(folder)
            } catch (_: Exception) {
                emptyList()
            }
            val siblings = entries.filter { !it.isFolder && it.format in imageExtensions }
            if (siblings.any { it.uri == uri }) images = siblings
        }
        if (order == ImageOrder.RANDOM) {
            val selected = images.indexOfFirst { it.uri == uri }.takeIf { it >= 0 }
            shuffle = ShuffledPages(count, seed, selected)
        }
    }

    fun sourceIndex(index: Int) = when (order) {
        ImageOrder.ASCENDING -> index
        ImageOrder.DESCENDING -> count - 1 - index
        ImageOrder.RANDOM -> checkNotNull(shuffle)[index]
    }

    fun imageAt(index: Int) = if (index in images.indices) images[sourceIndex(index)] else null

    fun initialIndex(recent: Recent?): Int {
        if (order == ImageOrder.RANDOM) return 0
        val source = if (images.isNotEmpty()) images.indexOfFirst { it.uri == uri }
            else recent?.index?.coerceIn(0, count - 1) ?: return 0
        // Ascending and descending mappings are their own inverses.
        return sourceIndex(source)
    }

    fun renderImage(
        index: Int,
        width: Int,
        height: Int,
        pagesPerScreen: Int,
        software: Boolean = false
    ): Drawable {
        val image = imageAt(index)
        if (image == null) return checkNotNull(media).render(sourceIndex(index), width, height, pagesPerScreen, software)
        if (image.uri == uri) return checkNotNull(media).render(0, width, height, pagesPerScreen, software)
        return Document(context, image.uri).use { sibling ->
            sibling.open()
            require(sibling.format in imageExtensions)
            checkNotNull(sibling.media).render(0, width, height, pagesPerScreen, software)
        }
    }

    private fun openProviderFile(): File {
        if (uri.scheme != "content") throw OpenError(R.string.no_access)
        val resolver = context.contentResolver
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME)
        val display = resolver.query(uri, columns, null, null)?.use {
            if (it.moveToFirst() && it.columnCount > 0) it.getString(0) else null
        }
        name = display?.takeIf(String::isNotBlank) ?: context.getString(R.string.fallback_name)
        format = formatFor(name, null) ?: formatFor(name, resolver.getType(uri))
            ?: throw OpenError(R.string.unsupported)
        return seekableFile()
    }

    fun zipCover(signal: CancellationSignal, decode: (ByteArray) -> Bitmap?): Bitmap? {
        signal.throwIfCanceled()
        val file = when (uri.scheme) {
            "lumi" -> SharedStorage.file(context, uri)
            "content" -> seekableFile(signal)
            else -> throw OpenError(R.string.no_access)
        }
        return MediaArchive.cover(file, context.cacheDir, signal::throwIfCanceled, decode)
    }

    private fun seekableFile(signal: CancellationSignal? = null): File {
        val fd = context.contentResolver.openFileDescriptor(uri, "r", signal) ?: throw OpenError(R.string.no_access)
        descriptor = fd
        signal?.throwIfCanceled()
        val direct = File("/proc/self/fd/${fd.fd}")
        // Some providers return pipes, or deny opening the descriptor a second time.
        val canReopen = runCatching {
            Os.lseek(fd.fileDescriptor, 0, OsConstants.SEEK_SET)
            FileInputStream(direct).use { it.channel.size() > 0 }
        }.getOrDefault(false)
        if (canReopen) return direct

        val local = File.createTempFile("document-", ".tmp", context.cacheDir)
        temporary = local
        val free = android.os.StatFs(context.cacheDir.path).availableBytes - 32L * 1024 * 1024
        val available = if (signal == null) free else minOf(free, ZIP_PREVIEW_BYTES)
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            descriptor = null
            local.outputStream().buffered().use { output ->
                val bytes = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    signal?.throwIfCanceled()
                    if (Thread.interrupted()) throw InterruptedException()
                    val n = input.read(bytes)
                    if (n < 0) break
                    total += n
                    if (total > available) throw OpenError(R.string.no_space)
                    output.write(bytes, 0, n)
                }
            }
        }
        return local
    }

    override fun close() {
        try {
            media?.close()
            reading?.close()
        } finally {
            descriptor?.close()
            temporary?.delete()
        }
    }

    companion object {
        fun formatFor(name: String, mime: String?): String? =
            name.substringAfterLast('.', "").lowercase().takeIf { it in types.values || it == "jpeg" }
                ?: types[mime?.lowercase()]

        private val types = mapOf(
            "image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp",
            "image/gif" to "gif", "text/plain" to "txt", "application/pdf" to "pdf",
            "application/zip" to "zip", "application/x-zip-compressed" to "zip",
            "application/epub+zip" to "epub"
        )
    }
}
