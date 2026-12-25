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
    val imageGroup get() = images.isNotEmpty()
    private var imageSources = emptyMap<Uri, Int>()
    private var selectedImage: Int? = null
    private var sequence: ImageSequence? = null
    val count get() = if (imageGroup) images.size else media?.count ?: checkNotNull(reading).count

    fun open(folder: Uri? = null, order: ImageOrder = ImageOrder.ASCENDING, seed: Long = Random.nextLong()) {
        val file = if (uri.scheme == "lumi") {
            val local = SharedStorage.file(context, uri)
            name = local.name
            format = formatFor(name, null) ?: throw OpenError(R.string.unsupported)
            local
        } else openProviderFile()
        when (format) {
            "txt", "epub" -> reading = ReadingBook(file, format)
            else -> media = MediaBook(file, format, context.resources, context.cacheDir, context.zipEncoding())
        }
        if (media == null) return
        if (folder != null && format in imageExtensions) {
            // A provider may allow opening this image but deny enumerating its parent.
            val entries = try {
                if (folder.scheme == "lumi") SharedStorage.list(context, folder) else Library(context).list(folder)
            } catch (_: Exception) {
                emptyList()
            }
            val siblings = entries.filter { !it.isFolder && it.format in imageExtensions }
            val sources = HashMap<Uri, Int>(siblings.size)
            siblings.forEachIndexed { index, image -> sources.putIfAbsent(image.uri, index) }
            selectedImage = sources[uri]
            if (selectedImage != null) {
                images = siblings
                imageSources = sources
            }
        }
        applyImageOrder(order, seed)
    }

    fun applyImageOrder(order: ImageOrder, seed: Long) {
        val book = media ?: return
        val sorted = if (images.isEmpty()) book.sortedIndices(order) else
            order.sortedIndices(images, LibraryEntry::name, LibraryEntry::modified, LibraryEntry::size)
        sequence = ImageSequence(count, order, seed, selectedImage, sorted)
    }

    fun sourceIndex(index: Int) = sequence?.sourceIndex(index) ?: index

    fun imageAt(index: Int) = if (index in images.indices) images[sourceIndex(index)] else null

    // The displayed name can change per page. History always identifies the outer file.
    fun pageName(index: Int, showInnerName: Boolean): String {
        if (showInnerName && format == "zip") return media?.archiveImageName(sourceIndex(index)) ?: name
        return imageAt(index)?.name ?: name
    }

    fun zipId(index: Int) = media?.archiveImageId(sourceIndex(index))

    fun bookmarkIndex(source: Int, zipId: String?, image: Uri?): Int? {
        val current = sequence ?: return null
        // A missing identity must never land on another image now occupying its slot.
        val target = when {
            image != null && zipId != null -> return null
            image != null -> imageSources[image] ?: return null
            zipId != null -> media?.archiveIndex(zipId) ?: return null
            source in 0 until count -> source
            else -> return null
        }
        return current.displayIndex(target)
    }

    fun savedSource(recent: Recent): Int =
        recent.zipId?.let { media?.archiveIndex(it) } ?: recent.index.coerceIn(0, count - 1)

    fun initialIndex(recent: Recent?): Int {
        val source = selectedImage ?: recent?.let(::savedSource) ?: return 0
        return sequence?.initialIndex(source) ?: source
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
        return MediaArchive.cover(file, context.cacheDir, signal::throwIfCanceled, context.zipEncoding(), decode)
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
