package com.rombench.core.inspector

import com.rombench.core.textures.Pica200Format
import com.rombench.core.textures.Pica200TextureCodec
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.Inflater

/**
 * The game's own name / publisher / icon, read from inside the file.
 * The icon is either decoded pixels ([iconArgb]) or PNG bytes ([iconPng], PSP) for the app to decode.
 */
data class GameIdentity(
    val title: String? = null,
    val publisher: String? = null,
    val serial: String? = null,
    val iconArgb: IntArray? = null,
    val iconWidth: Int = 0,
    val iconHeight: Int = 0,
    val iconPng: ByteArray? = null,
    /** Why name/icon could not be read, shown to the user. */
    val note: String? = null
) {
    val hasIcon get() = iconArgb != null || iconPng != null
}

object GameIdentityReader {

    private const val SMDH_SIZE = 0x36C0

    fun read(file: File, info: RomInfo): GameIdentity = try {
        RandomAccessFile(file, "r").use { raf ->
            when (info.format) {
                RomFormat.CIA -> readCia(raf)
                RomFormat.CCI -> readNcsd(raf)
                RomFormat.NCCH -> readNcch(raf, 0L) ?: GameIdentity(note = "No icon data (encrypted or not an application)")
                RomFormat.GC_ISO -> readGameCube(raf, info)
                RomFormat.WII_ISO -> GameIdentity(title = info.titleName, serial = info.titleId,
                    note = "Wii icons are inside encrypted partitions")
                RomFormat.RVZ, RomFormat.WIA -> readWiaHeader(raf)
                RomFormat.CSO -> readIso9660(CsoSectors(raf))
                RomFormat.ISO9660 -> readIso9660(RawSectors(raf))
                RomFormat.NSP, RomFormat.XCI -> GameIdentity(note = "Switch names and icons are inside encrypted data (needs Switch keys)")
                else -> GameIdentity()
            }
        }
    } catch (e: Exception) {
        GameIdentity(note = "Could not read name/icon: ${e.message ?: e.javaClass.simpleName}")
    }

    // ---------- 3DS ----------

    private fun align64(v: Long) = (v + 63) and 63L.inv()

    private fun readCia(raf: RandomAccessFile): GameIdentity {
        val h = bytes(raf, 0, 0x20)
        val hdr = le32(h, 0); val cert = le32(h, 8); val tik = le32(h, 0x0C); val tmd = le32(h, 0x10)
        val meta = le32(h, 0x14); val content = le64(h, 0x18)
        val contentOff = align64(hdr) + align64(cert) + align64(tik) + align64(tmd)
        val metaOff = contentOff + align64(content)
        if (meta >= 0x400 + SMDH_SIZE && metaOff + 0x400 + SMDH_SIZE <= raf.length()) {
            parseSmdh(bytes(raf, metaOff + 0x400, SMDH_SIZE))?.let { return it }
        }
        return readNcch(raf, contentOff)
            ?: GameIdentity(note = "Icon is inside encrypted content (convert with your keys first)")
    }

    private fun readNcsd(raf: RandomAccessFile): GameIdentity {
        val part0 = le32(bytes(raf, 0x120, 4), 0) * 0x200L
        return readNcch(raf, part0) ?: GameIdentity(note = "Icon is inside encrypted content (decrypt the cartridge first)")
    }

    /** Reads the SMDH from an NCCH's ExeFS; null when encrypted or missing. */
    private fun readNcch(raf: RandomAccessFile, base: Long): GameIdentity? {
        if (base + 0x200 > raf.length()) return null
        val h = bytes(raf, base, 0x200)
        if (String(h, 0x100, 4, Charsets.ISO_8859_1) != "NCCH") return null
        val noCrypto = (h[0x18F].toInt() and 0x04) != 0
        if (!noCrypto) return null
        val exefsOff = base + le32(h, 0x1A0) * 0x200L
        if (le32(h, 0x1A4) == 0L || exefsOff + 0x200 > raf.length()) return null
        val ex = bytes(raf, exefsOff, 0x200)
        for (i in 0 until 10) {
            val name = String(ex, i * 16, 8, Charsets.ISO_8859_1).trimEnd('\u0000')
            if (name == "icon") {
                val off = exefsOff + 0x200 + le32(ex, i * 16 + 8)
                val size = le32(ex, i * 16 + 12)
                if (size < SMDH_SIZE || off + SMDH_SIZE > raf.length()) return null
                return parseSmdh(bytes(raf, off, SMDH_SIZE))
            }
        }
        return null
    }

    /** SMDH: 16 language title blocks then a 48x48 RGB565 PICA-tiled icon. English (index 1) first. */
    fun parseSmdh(s: ByteArray): GameIdentity? {
        if (s.size < SMDH_SIZE || String(s, 0, 4, Charsets.ISO_8859_1) != "SMDH") return null
        fun utf16(off: Int, len: Int): String {
            var end = off
            while (end + 1 < off + len && (s[end].toInt() != 0 || s[end + 1].toInt() != 0)) end += 2
            return String(s, off, end - off, Charsets.UTF_16LE).trim()
        }
        val order = listOf(1) + (0 until 16).filter { it != 1 }
        var short = ""; var long = ""; var pub = ""
        for (lang in order) {
            val b = 0x8 + lang * 0x200
            short = utf16(b, 0x80); long = utf16(b + 0x80, 0x100); pub = utf16(b + 0x180, 0x80)
            if (short.isNotEmpty() || long.isNotEmpty()) break
        }
        val icon = Pica200TextureCodec.decodeToArgb(s.copyOfRange(0x24C0, 0x24C0 + 48 * 48 * 2), 48, 48, Pica200Format.RGB565)
        return GameIdentity(
            title = long.replace('\n', ' ').ifEmpty { short }.ifEmpty { null },
            publisher = pub.ifEmpty { null },
            iconArgb = icon, iconWidth = 48, iconHeight = 48
        )
    }

    // ---------- GameCube / Wii ----------

    private fun readGameCube(raf: RandomAccessFile, info: RomInfo): GameIdentity {
        val fstOff = be32(bytes(raf, 0x424, 4), 0)
        val fstSize = be32(bytes(raf, 0x428, 4), 0)
        if (fstOff <= 0 || fstSize !in 12..(32L shl 20) || fstOff + fstSize > raf.length()) {
            return GameIdentity(title = info.titleName, serial = info.titleId, note = "No file table")
        }
        val fst = bytes(raf, fstOff, fstSize.toInt())
        val count = be32(fst, 8).toInt()
        if (count <= 0 || count * 12L > fst.size) return GameIdentity(title = info.titleName, serial = info.titleId)
        val strBase = count * 12
        for (i in 1 until count) {
            val e = i * 12
            if (fst[e].toInt() != 0) continue // directory
            val nameOff = strBase + ((be32(fst, e).toInt()) and 0xFFFFFF)
            var end = nameOff
            while (end < fst.size && fst[end].toInt() != 0) end++
            if (nameOff >= fst.size) continue
            val name = String(fst, nameOff, end - nameOff, Charsets.ISO_8859_1)
            if (!name.equals("opening.bnr", ignoreCase = true)) continue
            val off = be32(fst, e + 4); val len = be32(fst, e + 8)
            if (len < 0x1820 + 0x140 || off + len > raf.length()) break
            val bnr = bytes(raf, off, minOf(len, 0x1960L).toInt())
            val magic = String(bnr, 0, 4, Charsets.ISO_8859_1)
            if (magic != "BNR1" && magic != "BNR2") break
            val jp = info.titleId?.getOrNull(3) == 'J'
            val cs = if (jp) charset("Shift_JIS") else Charsets.ISO_8859_1
            fun str(o: Int, n: Int): String { var z = o; while (z < o + n && bnr[z].toInt() != 0) z++; return String(bnr, o, z - o, cs).trim() }
            val fullName = str(0x1820 + 0x40, 0x40).ifEmpty { str(0x1820, 0x20) }
            val fullCompany = str(0x1820 + 0x80, 0x40).ifEmpty { str(0x1820 + 0x20, 0x20) }
            return GameIdentity(
                title = fullName.ifEmpty { info.titleName }, publisher = fullCompany.ifEmpty { null }, serial = info.titleId,
                iconArgb = decodeRgb5a3(bnr, 0x20, 96, 32), iconWidth = 96, iconHeight = 32
            )
        }
        return GameIdentity(title = info.titleName, serial = info.titleId, note = "No banner in this disc")
    }

    /** GameCube RGB5A3, 4x4 tiles, big-endian. */
    fun decodeRgb5a3(d: ByteArray, off: Int, w: Int, h: Int): IntArray {
        val out = IntArray(w * h); var p = off
        for (ty in 0 until h step 4) for (tx in 0 until w step 4) for (y in 0 until 4) for (x in 0 until 4) {
            val v = ((d[p].toInt() and 0xFF) shl 8) or (d[p + 1].toInt() and 0xFF); p += 2
            val argb = if (v and 0x8000 != 0) {
                val r = (v ushr 10) and 0x1F; val g = (v ushr 5) and 0x1F; val b = v and 0x1F
                (0xFF shl 24) or ((r * 255 / 31) shl 16) or ((g * 255 / 31) shl 8) or (b * 255 / 31)
            } else {
                val a = (v ushr 12) and 7; val r = (v ushr 8) and 0xF; val g = (v ushr 4) and 0xF; val b = v and 0xF
                ((a * 255 / 7) shl 24) or ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
            }
            val px = tx + x; val py = ty + y
            if (px < w && py < h) out[py * w + px] = argb
        }
        return out
    }

    /** RVZ / WIA keep a copy of the disc header at 0x58 (ID) and 0x78 (title). */
    private fun readWiaHeader(raf: RandomAccessFile): GameIdentity {
        val d = bytes(raf, 0x58, 0x80)
        val id = String(d, 0, 6, Charsets.ISO_8859_1).filter { it.isLetterOrDigit() }
        var z = 0x20; while (z < 0x80 && d[z].toInt() != 0) z++
        val title = String(d, 0x20, z - 0x20, Charsets.ISO_8859_1).trim()
        return GameIdentity(title = title.ifEmpty { null }, serial = id.ifEmpty { null },
            note = "Banner icon needs the disc unpacked (not read from compressed images)")
    }

    // ---------- ISO-9660 (PSP, PS1, PS2) ----------

    interface Sectors { val count: Long; fun read(lba: Long, n: Int): ByteArray }

    class RawSectors(private val raf: RandomAccessFile) : Sectors {
        override val count get() = raf.length() / 2048
        override fun read(lba: Long, n: Int): ByteArray = bytes(raf, lba * 2048, n * 2048)
    }

    /** Random-access reader over a CISO v1 (.cso) file. */
    class CsoSectors(private val raf: RandomAccessFile) : Sectors {
        private val total: Long; private val block: Int; private val align: Int; private val index: LongArray
        init {
            val h = bytes(raf, 0, 0x18)
            total = le64(h, 8); block = le32(h, 0x10).toInt(); align = h[0x15].toInt() and 0xFF
            require(block in 512..(1 shl 20)) { "Bad CSO block size" }
            val n = ((total + block - 1) / block).toInt() + 1
            require(n in 2..(1 shl 24)) { "Bad CSO size" }
            val raw = bytes(raf, 0x18, n * 4)
            index = LongArray(n) { le32(raw, it * 4) }
        }
        override val count get() = total / 2048
        private fun readBlock(b: Int): ByteArray {
            val start = (index[b] and 0x7FFFFFFF) shl align
            val end = (index[b + 1] and 0x7FFFFFFF) shl align
            val len = (end - start).toInt().coerceIn(0, block * 2)
            val data = bytes(raf, start, len)
            if (index[b] and 0x80000000L != 0L) return data.copyOf(block)
            val inf = Inflater(true); inf.setInput(data)
            val out = ByteArray(block); var o = 0
            while (o < block && !inf.finished()) { val r = inf.inflate(out, o, block - o); if (r == 0 && (inf.needsInput() || inf.needsDictionary())) break; o += r }
            inf.end(); return out
        }
        override fun read(lba: Long, n: Int): ByteArray {
            val out = ByteArray(n * 2048)
            var pos = lba * 2048; var o = 0
            while (o < out.size) {
                val b = (pos / block).toInt(); val inB = (pos % block).toInt()
                val blk = readBlock(b); val k = minOf(block - inB, out.size - o)
                System.arraycopy(blk, inB, out, o, k); o += k; pos += k
            }
            return out
        }
    }

    private class IsoFile(val lba: Long, val size: Long)

    private fun isoFind(sec: Sectors, path: String): IsoFile? {
        val pvd = sec.read(16, 1)
        if (String(pvd, 1, 5, Charsets.ISO_8859_1) != "CD001") return null
        var dir = IsoFile(le32(pvd, 156 + 2), le32(pvd, 156 + 10))
        val parts = path.split('/').filter { it.isNotEmpty() }
        for ((i, part) in parts.withIndex()) {
            val n = ((dir.size + 2047) / 2048).toInt().coerceIn(1, 64)
            val data = sec.read(dir.lba, n)
            var p = 0; var found: IsoFile? = null
            while (p < data.size) {
                val len = data[p].toInt() and 0xFF
                if (len == 0) { p = (p / 2048 + 1) * 2048; continue }
                val nameLen = data[p + 32].toInt() and 0xFF
                val name = String(data, p + 33, nameLen, Charsets.ISO_8859_1).substringBefore(';')
                if (name.equals(part, ignoreCase = true)) {
                    val isDir = (data[p + 25].toInt() and 2) != 0
                    if (isDir == (i < parts.lastIndex)) { found = IsoFile(le32(data, p + 2), le32(data, p + 10)); break }
                }
                p += len
            }
            dir = found ?: return null
        }
        return dir
    }

    private fun isoRead(sec: Sectors, f: IsoFile, max: Int): ByteArray {
        val n = minOf(f.size, max.toLong()).toInt()
        return sec.read(f.lba, (n + 2047) / 2048).copyOf(n)
    }

    private fun readIso9660(sec: Sectors): GameIdentity {
        isoFind(sec, "PSP_GAME/PARAM.SFO")?.let { sfoFile ->
            val sfo = parseSfo(isoRead(sec, sfoFile, 64 * 1024))
            val icon = isoFind(sec, "PSP_GAME/ICON0.PNG")?.let { isoRead(sec, it, 512 * 1024) }
            return GameIdentity(
                title = sfo["TITLE"], serial = sfo["DISC_ID"]?.let { if (it.length == 9) it.substring(0, 4) + "-" + it.substring(4) else it },
                iconPng = icon?.takeIf { it.size > 8 && it[1] == 'P'.code.toByte() }
            )
        }
        isoFind(sec, "SYSTEM.CNF")?.let { cnf ->
            val text = String(isoRead(sec, cnf, 4096), Charsets.ISO_8859_1)
            val boot = Regex("BOOT2?\\s*=\\s*cdrom0?:\\\\?([A-Za-z]{4})[_-](\\d{3})\\.(\\d{2})", RegexOption.IGNORE_CASE).find(text)
            val serial = boot?.let { "${it.groupValues[1].uppercase()}-${it.groupValues[2]}${it.groupValues[3]}" }
            return GameIdentity(serial = serial, note = "PlayStation discs have no name or icon inside; the serial identifies the game")
        }
        return GameIdentity()
    }

    /** PSP / PS3 PARAM.SFO key-value table. */
    fun parseSfo(d: ByteArray): Map<String, String> {
        if (d.size < 20 || d[1] != 'P'.code.toByte() || d[2] != 'S'.code.toByte() || d[3] != 'F'.code.toByte()) return emptyMap()
        val keyStart = le32(d, 8).toInt(); val dataStart = le32(d, 12).toInt(); val n = le32(d, 16).toInt()
        val out = LinkedHashMap<String, String>()
        for (i in 0 until n.coerceAtMost(256)) {
            val e = 20 + i * 16
            if (e + 16 > d.size) break
            val keyOff = keyStart + ((d[e].toInt() and 0xFF) or ((d[e + 1].toInt() and 0xFF) shl 8))
            val fmt = (d[e + 2].toInt() and 0xFF) or ((d[e + 3].toInt() and 0xFF) shl 8)
            val len = le32(d, e + 4).toInt(); val dOff = dataStart + le32(d, e + 12).toInt()
            if (keyOff >= d.size || dOff + len > d.size) continue
            var z = keyOff; while (z < d.size && d[z].toInt() != 0) z++
            val key = String(d, keyOff, z - keyOff, Charsets.US_ASCII)
            if (fmt == 0x0204 || fmt == 0x0004) out[key] = String(d, dOff, len, Charsets.UTF_8).trimEnd('\u0000').trim()
        }
        return out
    }

    // ---------- helpers ----------

    private fun bytes(raf: RandomAccessFile, off: Long, n: Int): ByteArray {
        require(off >= 0 && n >= 0 && off + n <= raf.length()) { "Read past end of file" }
        val b = ByteArray(n); raf.seek(off); raf.readFully(b); return b
    }
    private fun le32(b: ByteArray, o: Int): Long = ((b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
        ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24))
    private fun le64(b: ByteArray, o: Int): Long = le32(b, o) or (le32(b, o + 4) shl 32)
    private fun be32(b: ByteArray, o: Int): Long = ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
        ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
}
