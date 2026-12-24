package io.github.lumi.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeVisitor
import java.io.DataInputStream
import java.io.File
import java.net.URI
import java.net.URISyntaxException
import java.util.zip.ZipFile

internal class EpubSource(file: File) : ChapterSource {
    private val archive = ZipFile(file)
    private val spine = try {
        readSpine().also { require(it.isNotEmpty()) { "읽을 수 있는 EPUB 본문이 없습니다." } }
    } catch (error: Throwable) {
        archive.close()
        throw error
    }
    override val count get() = spine.size

    private fun readSpine(): List<String> {
        val container = document("META-INF/container.xml", Parser.xmlParser())
        val root = container.allElements.first { it.tag == "rootfile" }
        val path = requireNotNull(entryPath("", root.attr("full-path")))
        val elements: List<Element> = document(path, Parser.xmlParser()).allElements
        val manifest = elements.filter { it.tag == "item" }.associate {
            it.attr("id") to entryPath(path, it.attr("href"))
        }
        return elements.filter { it.tag == "itemref" }.mapNotNull {
            manifest[it.attr("idref")]
        }
    }

    override fun chapter(index: Int): ReadingChapter {
        val path = spine[index]
        val body = document(path, Parser.htmlParser()).body()
        body.select("script, style, template, iframe, object, [hidden]").remove()
        // Convert the document to native text and bitmap blocks. No WebView or URL handlers.
        val content = EpubContent { src ->
            entryPath(path, src)?.let { readEntry(it, 12 * 1024 * 1024) }
        }
        body.traverse(content)
        return content.finish()
    }

    private fun document(path: String, parser: Parser): Document {
        val bytes = requireNotNull(readEntry(path, 1024 * 1024)) { "EPUB 문서를 읽을 수 없습니다." }
        return Jsoup.parse(bytes.inputStream(), null, "", parser)
    }

    private fun readEntry(path: String, maxBytes: Int): ByteArray? {
        val entry = archive.getEntry(path) ?: return null
        if (entry.isDirectory || entry.size !in 1L..maxBytes.toLong()) return null
        val bytes = ByteArray(entry.size.toInt())
        DataInputStream(archive.getInputStream(entry)).use {
            it.readFully(bytes)
            require(it.read() == -1)
        }
        return bytes
    }

    override fun close() = archive.close()
}

private val Node.tag get() = normalName().substringAfter(':')

private fun entryPath(base: String, reference: String): String? {
    val uri = try {
        URI(reference.trim().replace(" ", "%20"))
    } catch (_: URISyntaxException) {
        return null
    }
    if (uri.isAbsolute || uri.rawAuthority != null) return null
    val path = uri.path
    if (path.isBlank() || path.startsWith('/') || '\\' in path || '\u0000' in path) return null
    val parts = mutableListOf<String>()
    for (part in (base.substringBeforeLast('/', "") + "/" + path).split('/')) {
        when (part) {
            "", "." -> continue
            ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
            else -> parts.add(part)
        }
    }
    return parts.joinToString("/")
}

private class EpubContent(private val loadImage: (String) -> ByteArray?) : NodeVisitor {
    private val blocks = mutableListOf<ReadingBlock>()
    private val text = StringBuilder()
    private val styles = mutableListOf<ReadingStyle>()
    private val starts = mutableMapOf<Node, Int>()
    private val whitespace = Regex("[\\t\\n\\r ]+")
    private var preformatted = 0
    private var imageCount = 0
    private var remainingPixels = 6_000_000L

    override fun head(node: Node, depth: Int) {
        if (node is TextNode) {
            val raw = node.wholeText
            if (preformatted > 0) text.append(raw) else {
                val value = whitespace.replace(raw, " ")
                if (text.isEmpty() || text.last() == '\n' || text.last() == ' ') {
                    text.append(value.trimStart(' '))
                } else text.append(value)
            }
        }
        if (node !is Element) return
        if (node.isBlock) lineBreak()
        when (node.tag) {
            "h1", "h2", "h3", "h4", "h5", "h6", "b", "strong", "i", "em" -> starts[node] = text.length
            "pre" -> preformatted++
            "br" -> text.append('\n')
            "li" -> text.append("• ")
            "img", "image" -> addImage(node)
        }
    }

    override fun tail(node: Node, depth: Int) {
        if (node !is Element) return
        val start = starts.remove(node)
        if (start != null && start < text.length && styles.size < 4096) {
            styles.add(ReadingStyle(start, text.length, node.tag))
        }
        if (node.tag == "pre") preformatted--
        if (node.isBlock) lineBreak()
    }

    private fun lineBreak() {
        if (text.isNotEmpty() && text.last() != '\n') text.append('\n')
    }

    private fun addImage(node: Element) {
        val src = node.attr("src").ifEmpty { node.attr("xlink:href") }.ifEmpty { node.attr("href") }
        val alt = node.attr("alt")
        val bitmap = if (imageCount++ < 32 && remainingPixels > 0) loadImage(src)?.let(::decode) else null
        if (bitmap == null) {
            text.append(alt)
        } else {
            flush()
            blocks.add(ReadingBlock.Picture(bitmap, alt))
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val width = options.outWidth
        val height = options.outHeight
        if (width !in 1..65535 || height !in 1..65535) return null
        val budget = minOf(remainingPixels, 2_000_000L)
        var sample = 1
        while ((width + sample - 1L) / sample * ((height + sample - 1L) / sample) > budget) {
            sample *= 2
        }
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also {
            remainingPixels -= it.width.toLong() * it.height
        }
    }

    private fun flush() {
        val value = text.toString().trimEnd()
        if (value.isNotEmpty()) {
            val visible = styles.filter { it.start < value.length }.map { it.copy(end = minOf(it.end, value.length)) }
            blocks.add(ReadingBlock.Text(value, visible))
        }
        text.clear()
        styles.clear()
        starts.clear()
    }

    fun finish(): ReadingChapter {
        flush()
        require(blocks.isNotEmpty()) { "이 장에 표시할 내용이 없습니다." }
        return ReadingChapter(blocks)
    }
}
