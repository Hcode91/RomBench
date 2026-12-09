package com.rombench.core.assets

/**
 * Decides how to show one file in the in-app browser, decoding game formats on the fly.
 * Pure JVM so it can be unit-tested; the app turns the result into Bitmaps / MediaPlayer / text.
 */
object AssetPreviewer {

    sealed class Preview(val info: String) {
        class Image(val argb: IntArray, val width: Int, val height: Int, info: String) : Preview(info)
        class Sprites(val sprites: List<SpriteImage>, info: String) : Preview(info)
        class Audio(val wav: ByteArray, val durationSec: Double, info: String) : Preview(info)
        class Text(val text: String, val truncated: Boolean, info: String) : Preview(info)
        class Hex(val dump: String, info: String) : Preview(info)
        /** Standard image (PNG/JPEG/…) – the app decodes it with the platform codec. */
        class PlatformImage(val bytes: ByteArray, info: String) : Preview(info)
        class PlatformAudio(val bytes: ByteArray, val extension: String, info: String) : Preview(info)
    }

    class SpriteImage(val name: String, val argb: IntArray, val width: Int, val height: Int)

    enum class Category { IMAGE, AUDIO, TEXT, ARCHIVE_INDEX, OTHER }

    private const val TEXT_LIMIT = 256 * 1024
    private const val HEX_LIMIT = 4096

    /** Cheap guess from the first bytes and the name, used for list icons and thumbnails. */
    fun categorize(name: String, head: ByteArray): Category {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            GamelionN3dsImage.isN3ds(head) || isPng(head) || isJpeg(head) || ext in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif") -> Category.IMAGE
            CwavDecoder.isCwav(head) || ext in setOf("wav", "ogg", "mp3", "m4a", "flac") -> Category.AUDIO
            name.endsWith(".xml.bin", true) || ext in setOf("txt", "xml", "json", "lvl", "nfo", "cst", "ini", "cfg", "log", "csv") -> Category.TEXT
            else -> Category.OTHER
        }
    }

    fun preview(name: String, d: ByteArray, sibling: (String) -> ByteArray? = { null }): Preview {
        val ext = name.substringAfterLast('.', "").lowercase()
        val size = sizeLabel(d.size.toLong())
        try {
            if (GamelionN3dsImage.isN3ds(d)) {
                val img = GamelionN3dsImage.decode(d)
                return Preview.Image(img.cropArgb(), img.width, img.height,
                    "Gamelion N3DS texture • ${img.width}×${img.height} • ${if (img.bytesPerPixel == 4) "RGBA8" else "RGB8"} • $size")
            }
            if (CwavDecoder.isCwav(d)) {
                val i = CwavDecoder.readInfo(d)
                val dur = i.sampleCount.toDouble() / i.sampleRate
                val desc = "CWAV • ${i.encodingName} • ${i.sampleRate} Hz • ${if (i.channels == 1) "mono" else "${i.channels} ch"} • %.1f s".format(dur) +
                    (if (i.looping) " • loops" else "") + " • $size"
                return if (i.encoding in 0..2) Preview.Audio(CwavDecoder.toWav(d), dur, desc) else hex(d, "$desc (not decodable yet)")
            }
            if (ClawBinaryXml.looksLikeBinaryXml(d)) {
                runCatching { ClawBinaryXml.toXml(d) }.getOrNull()?.let { return text(it, "Claw binary XML • $size") }
            }
            if (ext == "bin") {
                val stem = name.substringBeforeLast('.')
                val tex = sibling("$stem.n3ds")
                val sprites = if (tex != null) runCatching { ClawSpriteAtlas.parse(d) }.getOrNull() else null
                if (tex != null && sprites != null) {
                    val img = GamelionN3dsImage.decode(tex)
                    val list = sprites.filter { it.width in 1..4096 && it.height in 1..4096 }
                        .map { SpriteImage(it.name, ClawSpriteAtlas.compose(it, img), it.width, it.height) }
                    return Preview.Sprites(list, "Sprite atlas • ${list.size} sprites from $stem.n3ds • $size")
                }
            }
        } catch (e: Exception) {
            return hex(d, "Could not decode: ${e.message ?: e.javaClass.simpleName} • $size")
        }
        if (isPng(d) || isJpeg(d) || ext in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif")) return Preview.PlatformImage(d, "${ext.uppercase()} image • $size")
        if (isRiffWave(d) || ext in setOf("wav", "ogg", "mp3", "m4a", "flac")) return Preview.PlatformAudio(d, ext.ifEmpty { "wav" }, "${ext.uppercase()} audio • $size")
        if (d.size >= 4 && String(d, 0, 4, Charsets.ISO_8859_1) == "DVLB") return hex(d, "PICA200 shader binary (DVLB) • $size")
        if (GameAssetConverter.isText(d)) return text(String(d, 0, minOf(d.size, TEXT_LIMIT), Charsets.UTF_8), "Text • $size", d.size > TEXT_LIMIT)
        return hex(d, "Unknown format • $size")
    }

    private fun text(s: String, info: String, truncated: Boolean = false) =
        Preview.Text(if (s.length > TEXT_LIMIT) s.substring(0, TEXT_LIMIT) else s, truncated || s.length > TEXT_LIMIT, info)

    fun hex(d: ByteArray, info: String): Preview.Hex {
        val n = minOf(d.size, HEX_LIMIT)
        val sb = StringBuilder()
        var o = 0
        while (o < n) {
            sb.append("%06X  ".format(o))
            for (i in 0 until 16) {
                if (o + i < n) sb.append("%02X ".format(d[o + i].toInt() and 0xFF)) else sb.append("   ")
                if (i == 7) sb.append(' ')
            }
            sb.append(' ')
            for (i in 0 until 16) {
                if (o + i >= n) break
                val c = d[o + i].toInt() and 0xFF
                sb.append(if (c in 0x20..0x7E) c.toChar() else '.')
            }
            sb.append('\n'); o += 16
        }
        if (d.size > n) sb.append("… ${d.size - n} more bytes\n")
        return Preview.Hex(sb.toString(), info)
    }

    fun sizeLabel(b: Long) = when {
        b >= 1 shl 20 -> "%.1f MB".format(b / 1048576.0)
        b >= 1024 -> "%.1f KB".format(b / 1024.0)
        else -> "$b B"
    }

    private fun isPng(d: ByteArray) = d.size >= 8 && (d[0].toInt() and 0xFF) == 0x89 && d[1] == 'P'.code.toByte() && d[2] == 'N'.code.toByte()
    private fun isJpeg(d: ByteArray) = d.size >= 3 && (d[0].toInt() and 0xFF) == 0xFF && (d[1].toInt() and 0xFF) == 0xD8
    private fun isRiffWave(d: ByteArray) = d.size >= 12 && String(d, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(d, 8, 4, Charsets.ISO_8859_1) == "WAVE"
}
