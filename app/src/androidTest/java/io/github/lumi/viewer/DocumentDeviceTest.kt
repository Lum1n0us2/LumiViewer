package io.github.lumi.viewer

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.pdf.PdfDocument
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class DocumentDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun withDocument(name: String, write: (OutputStream) -> Unit, check: (Document) -> Unit) {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use(write)
            Document(context, uri).use {
                it.open()
                check(it)
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun pdfRendersEachPageInOrder() {
        withDocument("pages.pdf", { out ->
            val pdf = PdfDocument()
            try {
                listOf(Color.RED, Color.BLUE).forEachIndexed { i, color ->
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(80, 100, i + 1).create())
                    page.canvas.drawColor(color)
                    pdf.finishPage(page)
                }
                pdf.writeTo(out)
            } finally {
                pdf.close()
            }
        }) { doc ->
            assertEquals(2, doc.count)
            val pdf = requireNotNull(doc.media)
            assertEquals(Color.BLUE, (pdf.render(1, 80, 100) as BitmapDrawable).bitmap.getPixel(40, 50))
            assertEquals(Color.RED, (pdf.render(0, 80, 100) as BitmapDrawable).bitmap.getPixel(40, 50))
        }
    }

    @Test fun zipAndKoreanTextUseProviderDescriptors() {
        withDocument("pages.zip", { out ->
            ZipOutputStream(out).use { zip ->
                for (n in listOf(10, 2)) {
                    zip.putNextEntry(ZipEntry("pages/$n.png"))
                    val bitmap = android.graphics.Bitmap.createBitmap(20, 20, android.graphics.Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(if (n == 2) Color.RED else Color.BLUE)
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, zip))
                    zip.closeEntry()
                }
            }
        }) { doc ->
            assertEquals(2, doc.count)
            val page = doc.media!!.render(0, 80, 80) as BitmapDrawable
            val readable = page.bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            assertEquals(Color.RED, readable.getPixel(1, 1))
        }
        withDocument("korean.txt", { it.write("한글".toByteArray(charset("EUC-KR"))) }) { doc ->
            val text = doc.reading!!.chapter(0).blocks.single() as ReadingBlock.Text
            assertEquals("한글", text.value)
        }
    }

    @Test fun koreanZipNamesUseTheWindowsMappingOnDevice() {
        withDocument("korean-names.zip", { out ->
            // Raw 8C 63 is 똠 in Windows-949. The fixture needs no Korean encoder.
            ZipOutputStream(out, Charsets.ISO_8859_1).use { zip ->
                zip.putNextEntry(ZipEntry("pages/\u008cc.png"))
                zip.write(1)
            }
        }) { doc ->
            assertEquals("똠.png", doc.pageName(0, showInnerName = true))
        }
    }
}
