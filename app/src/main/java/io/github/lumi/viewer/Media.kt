package io.github.lumi.viewer

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class MediaBook internal constructor(
    private val file: File,
    extension: String,
    private val resources: Resources,
    cacheDir: File? = null,
    encoding: ZipEncoding = ZipEncoding.AUTO
) : Closeable {
    private val archive = if (extension == "zip") MediaArchive(file, cacheDir, encoding) else null
    private val pdf = if (extension == "pdf") openPdf(file) else null
    private var closed = false
    val count = archive?.count ?: pdf?.pageCount ?: 1

    internal fun sortedIndices(order: ImageOrder): IntArray? = archive?.sortedIndices(order)

    internal fun archiveImageName(index: Int): String? = archive?.imageName(index)

    internal fun archiveImageId(index: Int) = archive?.imageId(index)

    internal fun archiveIndex(id: String) = archive?.indexOf(id)

    init {
        require(archive != null || pdf != null || extension in imageExtensions)
        if (count == 0) {
            close()
            throw IOException("PDF에 페이지가 없습니다.")
        }
    }

    @Synchronized
    fun render(
        index: Int,
        width: Int,
        height: Int,
        pagesPerScreen: Int = 1,
        software: Boolean = false
    ): Drawable {
        if (closed) throw IOException("파일이 닫혔습니다.")
        require(index in 0 until count && width > 0 && height > 0)
        if (pdf != null) {
            return pdf.openPage(index).use { page ->
                val (w, h) = renderSize(page.width, page.height, width, height,
                    vector = true, pagesPerScreen = pagesPerScreen)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                BitmapDrawable(resources, bitmap)
            }
        }
        val source = if (archive == null) {
            ImageDecoder.createSource(file)
        } else {
            ImageDecoder.createSource(ByteBuffer.wrap(archive.read(index)))
        }
        return ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
            if (software) decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val size = info.size
            val (w, h) = renderSize(size.width, size.height, width, height, pagesPerScreen = pagesPerScreen)
            decoder.setTargetSize(w, h)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        archive?.close()
        pdf?.close()
    }
}

private fun openPdf(file: File): PdfRenderer {
    val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    return try {
        PdfRenderer(fd)
    } catch (e: Exception) {
        fd.close()
        throw IOException("PDF를 열 수 없습니다. 파일 손상이나 암호 설정을 확인하세요.", e)
    }
}

internal fun renderSize(
    width: Int,
    height: Int,
    viewportWidth: Int,
    viewportHeight: Int,
    vector: Boolean = false,
    pagesPerScreen: Int = 1
): Pair<Int, Int> {
    require(width > 0 && height > 0 && pagesPerScreen in 1..2)
    val fitX = viewportWidth.toDouble() / width
    val fitY = viewportHeight.toDouble() / height
    // Leave room for page turns and the compressed bytes of animated images.
    val pixels = min(6_000_000L, Runtime.getRuntime().maxMemory() / 32) / pagesPerScreen
    val scale = minOf(
        max(2 * min(fitX, fitY), max(fitX, fitY)),
        sqrt(pixels.toDouble() / width / height),
        8192.0 / max(width, height),
        if (vector) Double.MAX_VALUE else 1.0
    )
    return max(1, (width * scale).toInt()) to max(1, (height * scale).toInt())
}
