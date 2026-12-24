package io.github.lumi.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaDecodeTest {
    @get:Rule val temp = TemporaryFolder()
    private val resources get() = RuntimeEnvironment.getApplication().resources

    private fun image(format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.CYAN)
        val output = ByteArrayOutputStream()
        check(bitmap.compress(format, 100, output))
        return output.toByteArray()
    }

    @Test fun decodesAndDownsizesStillImages() {
        for ((extension, format) in listOf(
            "jpg" to Bitmap.CompressFormat.JPEG,
            "png" to Bitmap.CompressFormat.PNG,
            "webp" to Bitmap.CompressFormat.WEBP_LOSSLESS
        )) {
            val file = temp.newFile().apply { writeBytes(image(format)) }
            MediaBook(file, extension, resources).use { book ->
                assertEquals(1, book.count)
                val page = book.render(0, 16, 8) as BitmapDrawable
                assertEquals(32, page.bitmap.width)
                assertEquals(16, page.bitmap.height)
            }
        }
    }

    @Test fun keepsBothFramesOfAnAnimatedGifInAZip() {
        // Two 1x1 frames, red then blue.
        val gif = Base64.getDecoder().decode(
            "R0lGODlhAQABAIAAAP8AAAAA/yH5BAAKAAAALAAAAAABAAEAAAICRAEAIfkEAAoAAAAsAAAAAAEAAQAAAgJMAQA7"
        )
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("10.gif"))
            out.write(gif)
            out.closeEntry()
            out.putNextEntry(ZipEntry("2.png"))
            out.write(image(Bitmap.CompressFormat.PNG))
            out.closeEntry()
        }
        val book = MediaBook(file, "zip", resources)
        book.use {
            assertEquals(2, it.count)
            assertTrue(it.render(1, 80, 80) is AnimatedImageDrawable)
            assertEquals(64, (it.render(0, 80, 80) as BitmapDrawable).bitmap.width)
        }
        assertThrows(IOException::class.java) { book.render(0, 80, 80) }
    }
}
