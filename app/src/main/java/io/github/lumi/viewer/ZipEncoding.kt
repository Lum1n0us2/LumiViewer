package io.github.lumi.viewer

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.zip.CRC32
import org.apache.commons.compress.archivers.zip.UnicodePathExtraField
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry

internal enum class ZipEncoding { AUTO, UTF8, CP949, EUC_KR, SHIFT_JIS }

// Decode each central-directory name independently. Even one volume can mix
// encodings when files have been added with different archivers.
internal class ZipNames(private val preference: ZipEncoding) {
    private val utf8 = Charsets.UTF_8.newDecoder()
    // "CP949" selects IBM949 on some runtimes. Prefer Microsoft's Korean mapping.
    private val korean by lazy { decoder("windows-949", "MS949", "x-windows-949", "windows-949-2000", "EUC-KR") }
    private val euc by lazy { decoder("EUC-KR") }
    private val japanese by lazy { decoder("Shift_JIS", "windows-31j") }

    private fun decoder(vararg names: String) =
        names.firstOrNull(Charset::isSupported)?.let { Charset.forName(it).newDecoder() }

    // CharsetDecoder reports malformed input. String(bytes, charset) silently
    // replaces invalid bytes, preventing another decoder from trying them.
    private fun decode(bytes: ByteArray, encoding: ZipEncoding): String? {
        val decoder = when (encoding) {
            ZipEncoding.AUTO -> return null
            ZipEncoding.UTF8 -> utf8
            ZipEncoding.CP949 -> korean
            ZipEncoding.EUC_KR -> euc
            ZipEncoding.SHIFT_JIS -> japanese
        } ?: return null
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString().takeUnless { '\uFFFD' in it || '\u0000' in it }
        } catch (_: CharacterCodingException) {
            null
        }
    }

    fun name(entry: ZipArchiveEntry): String {
        val raw = entry.rawName
        decode(raw, preference)?.let { return it }
        val utf = decode(raw, ZipEncoding.UTF8)
        if (utf != null && entry.generalPurposeBit.usesUTF8ForNames()) return utf

        // An Info-ZIP Unicode Path is authoritative only for its original bytes.
        val path = entry.getExtraField(UnicodePathExtraField.UPATH_ID) as? UnicodePathExtraField
        if (path != null && path.nameCRC32 == CRC32().apply { update(raw) }.value) {
            decode(path.unicodeName, ZipEncoding.UTF8)?.takeIf(String::isNotEmpty)?.let { return it }
        }

        if (utf != null) {
            // Some unflagged KS X 1001 syllables also form Latin UTF-8, e.g.
            // C3 B9 is both 첫 and ù. Only prefer Korean for this narrow overlap.
            if (utf.any { it > '\u007f' } && utf.all { it <= '\u024f' }) {
                decode(raw, ZipEncoding.CP949)?.takeIf { it.any { c -> c in '가'..'힣' } }?.let { return it }
            }
            return utf
        }
        val ko = decode(raw, ZipEncoding.CP949) ?: decode(raw, ZipEncoding.EUC_KR)
        val ja = decode(raw, ZipEncoding.SHIFT_JIS)
        if (ko == null) return ja ?: raw.toString(Charsets.UTF_8)
        if (ja == null) return ko
        // Common Korean pairs often look like half-width kana in Shift-JIS.
        // Conversely, Japanese kana and kanji can look like rare CP949 syllables.
        if (ja.any { it in '\uff61'..'\uff9f' }) return ko
        if (ja.any { it in '\u3041'..'\u30ff' } || ja.count { it in '一'..'鿿' } >= 2) return ja
        return ko
    }
}
