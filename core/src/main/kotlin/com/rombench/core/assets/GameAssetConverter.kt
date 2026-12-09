package com.rombench.core.assets

import java.io.File

/**
 * Walks an extracted RomFS (or any folder) and converts every file it recognises by content
 * into something viewable. Output mirrors the input folder tree:
 *
 *  - Gamelion `.n3ds` textures → `.png` (visible area only)
 *  - CWAV audio (any extension, e.g. `.adpcm`) → `.wav`
 *  - Claw binary XML (`.xml.bin`) → `.xml`
 *  - Claw sprite atlas (`name.bin` + `name.n3ds`) → `name_atlas.json` + `name_sprites/…png`
 *  - plain-text files (levels, configs, logs) → copied with `.txt` added
 *  - anything else → copied unchanged and listed in `REPORT.txt`
 */
object GameAssetConverter {

    enum class Kind(val label: String) {
        TEXTURE("Gamelion N3DS texture → PNG"),
        AUDIO("CWAV audio → WAV"),
        XML("Claw binary XML → XML"),
        ATLAS("Sprite atlas → JSON + sprite PNGs"),
        TEXT("Plain text → TXT"),
        SHADER("PICA200 shader (DVLB), copied"),
        RAW("Unknown, copied"),
        FAILED("Failed, copied")
    }

    data class Entry(val path: String, val kind: Kind, val outputs: Int, val note: String = "")

    data class Summary(val entries: List<Entry>) {
        fun count(k: Kind) = entries.count { it.kind == k }
        val filesWritten get() = entries.sumOf { it.outputs }
        fun describe() = Kind.entries.filter { count(it) > 0 }.joinToString("\n") { "${count(it)} × ${it.label}" }
    }

    private const val MAX_FILE = 128L * 1024 * 1024

    fun convertDirectory(
        inputDir: File,
        outputDir: File,
        onProgress: ((Float, String) -> Unit)? = null
    ): Summary {
        require(inputDir.isDirectory) { "Not a folder: $inputDir" }
        outputDir.mkdirs()
        val outCanon = outputDir.canonicalPath
        val files = inputDir.walkTopDown()
            .onEnter { !it.canonicalPath.startsWith(outCanon) }
            .filter { it.isFile }
            .sortedBy { it.path }
            .toList()
        val entries = ArrayList<Entry>()
        files.forEachIndexed { i, f ->
            val rel = f.relativeTo(inputDir).path.replace('\\', '/')
            onProgress?.invoke(i.toFloat() / files.size.coerceAtLeast(1), "Converting $rel (${i + 1}/${files.size})")
            entries += try {
                convertOne(f, rel, outputDir)
            } catch (e: Exception) {
                runCatching { copyRaw(f, File(outputDir, rel)) }
                Entry(rel, Kind.FAILED, 1, e.message ?: e.javaClass.simpleName)
            } catch (e: OutOfMemoryError) {
                Entry(rel, Kind.FAILED, 0, "out of memory")
            }
        }
        val summary = Summary(entries)
        File(outputDir, "REPORT.txt").writeText(buildReport(summary))
        onProgress?.invoke(1f, "Converted ${files.size} files")
        return summary
    }

    fun convertOne(f: File, rel: String, outputDir: File): Entry {
        val target = File(outputDir, rel)
        target.parentFile?.mkdirs()
        if (f.length() > MAX_FILE) { copyRaw(f, target); return Entry(rel, Kind.RAW, 1, "too large to inspect") }
        val d = f.readBytes()
        val stem = f.name.substringBeforeLast('.')

        if (GamelionN3dsImage.isN3ds(d)) {
            val img = GamelionN3dsImage.decode(d)
            File(target.parentFile, "$stem.png").writeBytes(img.toPng())
            return Entry(rel, Kind.TEXTURE, 1, "${img.width}x${img.height} ${if (img.bytesPerPixel == 4) "RGBA8" else "RGB8"}")
        }
        if (CwavDecoder.isCwav(d)) {
            val info = CwavDecoder.readInfo(d)
            return if (info.encoding in 0..2) {
                File(target.parentFile, "$stem.wav").writeBytes(CwavDecoder.toWav(d))
                Entry(rel, Kind.AUDIO, 1, "${info.encodingName} ${info.sampleRate} Hz ${info.channels}ch " +
                    "%.1fs".format(info.sampleCount.toDouble() / info.sampleRate) + if (info.looping) " loop@${info.loopStart}" else "")
            } else {
                copyRaw(f, target); Entry(rel, Kind.RAW, 1, "CWAV ${info.encodingName} not decoded")
            }
        }
        if (ClawBinaryXml.looksLikeBinaryXml(d)) {
            val xml = runCatching { ClawBinaryXml.toXml(d) }.getOrNull()
            if (xml != null) {
                val name = if (f.name.endsWith(".xml.bin", true)) f.name.dropLast(4) else "$stem.xml"
                File(target.parentFile, name).writeText(xml)
                return Entry(rel, Kind.XML, 1)
            }
        }
        val atlasTex = File(f.parentFile, "$stem.n3ds")
        if (f.extension.equals("bin", true) && atlasTex.isFile) {
            val sprites = runCatching { ClawSpriteAtlas.parse(d) }.getOrNull()
            if (sprites != null) {
                File(target.parentFile, "${stem}_atlas.json").writeText(ClawSpriteAtlas.toJson(sprites))
                val img = GamelionN3dsImage.decode(atlasTex.readBytes())
                val spriteDir = File(target.parentFile, "${stem}_sprites")
                var written = 1
                for (s in sprites) {
                    if (s.width <= 0 || s.height <= 0) continue
                    val safe = s.name.split('/', '\\').filter { it.isNotEmpty() && it != "." && it != ".." }
                        .joinToString("/") { it.replace(Regex("[^A-Za-z0-9._ -]"), "_") }
                    if (safe.isEmpty()) continue
                    val out = File(spriteDir, if (safe.endsWith(".png", true)) safe else "$safe.png")
                    out.parentFile?.mkdirs()
                    out.writeBytes(PngWriter.encodeArgb(ClawSpriteAtlas.compose(s, img), s.width, s.height))
                    written++
                }
                return Entry(rel, Kind.ATLAS, written, "${sprites.size} sprites")
            }
        }
        if (d.size >= 4 && d[0] == 'D'.code.toByte() && d[1] == 'V'.code.toByte() && d[2] == 'L'.code.toByte() && d[3] == 'B'.code.toByte()) {
            copyRaw(f, target); return Entry(rel, Kind.SHADER, 1)
        }
        if (isText(d)) {
            val ext = f.extension.lowercase()
            val name = if (ext in setOf("txt", "xml", "json", "ini", "cfg", "csv")) f.name else "${f.name}.txt"
            File(target.parentFile, name).writeBytes(d)
            return Entry(rel, Kind.TEXT, 1)
        }
        copyRaw(f, target)
        return Entry(rel, Kind.RAW, 1)
    }

    fun isText(d: ByteArray): Boolean {
        if (d.isEmpty()) return false
        val n = minOf(d.size, 64 * 1024)
        var bad = 0
        for (i in 0 until n) {
            val c = d[i].toInt() and 0xFF
            if (c == 0) return false
            if (c < 0x20 && c != 9 && c != 10 && c != 13) bad++
        }
        return bad * 100 < n
    }

    private fun copyRaw(f: File, target: File) {
        target.parentFile?.mkdirs()
        f.copyTo(target, overwrite = true)
    }

    private fun buildReport(s: Summary) = buildString {
        append("RomBench asset conversion report\n\n")
        append(s.describe()).append("\n\n")
        for (e in s.entries) {
            append(e.kind.name.padEnd(8)).append(' ').append(e.path)
            if (e.note.isNotEmpty()) append("  — ").append(e.note)
            append('\n')
        }
    }
}
