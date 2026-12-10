package com.rombench.core.patcher

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.Adler32

/**
 * Applies xdelta3 / VCDIFF (RFC 3284) patches, written from the RFC for RomBench.
 *
 * Streams: the source and output are random-access files and the patch is read once, window by
 * window, so multi-GB disc images work without loading them into memory.
 * Supported: default code table, VCD_SOURCE / VCD_TARGET windows, xdelta3's per-window Adler-32
 * check (used to catch a wrong base file) and application header.
 * Not supported (clear error): xdelta3 secondary compression (DJW / FGK / LZMA) and custom code tables.
 */
object XdeltaPatcher {

    class Result(val windows: Int, val outputSize: Long, val checksummedWindows: Int)

    class UnsupportedPatchException(message: String) : IllegalArgumentException(message)

    fun isXdelta(head: ByteArray) = head.size >= 4 && (head[0].toInt() and 0xFF) == 0xD6 &&
        (head[1].toInt() and 0xFF) == 0xC3 && (head[2].toInt() and 0xFF) == 0xC4

    private const val NOOP = 0; private const val ADD = 1; private const val RUN = 2; private const val COPY = 3
    private const val S_NEAR = 4; private const val S_SAME = 3

    /** RFC 3284 §5.6 default code table: (type1, size1, mode1, type2, size2, mode2). */
    private val table: Array<IntArray> by lazy {
        val t = ArrayList<IntArray>()
        t += intArrayOf(RUN, 0, 0, NOOP, 0, 0)
        for (s in 0..17) t += intArrayOf(ADD, s, 0, NOOP, 0, 0)
        for (m in 0..8) {
            t += intArrayOf(COPY, 0, m, NOOP, 0, 0)
            for (s in 4..18) t += intArrayOf(COPY, s, m, NOOP, 0, 0)
        }
        for (m in 0..5) for (a in 1..4) for (c in 4..6) t += intArrayOf(ADD, a, 0, COPY, c, m)
        for (m in 6..8) for (a in 1..4) t += intArrayOf(ADD, a, 0, COPY, 4, m)
        for (m in 0..8) t += intArrayOf(COPY, 4, m, ADD, 1, 0)
        check(t.size == 256) { "code table size ${t.size}" }
        t.toTypedArray()
    }

    fun apply(source: File, patch: File, output: File, onProgress: ((Float) -> Unit)? = null): Result {
        output.parentFile?.mkdirs()
        val patchLen = patch.length().coerceAtLeast(1)
        RandomAccessFile(source, "r").use { src ->
            RandomAccessFile(output, "rw").use { out ->
                out.setLength(0)
                CountingStream(BufferedInputStream(patch.inputStream(), 1 shl 16)).use { input ->
                    return run(src, input, out) { onProgress?.invoke(input.count.toFloat() / patchLen) }
                }
            }
        }
    }

    private class CountingStream(val inner: InputStream) : InputStream() {
        var count = 0L
        override fun read(): Int = inner.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len).also { if (it > 0) count += it }
        override fun close() = inner.close()
    }

    private fun InputStream.byte(): Int { val b = read(); if (b < 0) throw EOFException("Patch is truncated"); return b }
    private fun InputStream.varint(): Long {
        var v = 0L
        repeat(10) { val b = byte(); v = (v shl 7) or (b and 0x7F).toLong(); if (b and 0x80 == 0) return v }
        throw IllegalArgumentException("Bad number in patch")
    }
    private fun InputStream.bytes(n: Int): ByteArray {
        val b = ByteArray(n); var o = 0
        while (o < n) { val r = read(b, o, n - o); if (r < 0) throw EOFException("Patch is truncated"); o += r }
        return b
    }

    private fun run(src: RandomAccessFile, input: CountingStream, out: RandomAccessFile, progress: () -> Unit): Result {
        val magic = input.bytes(4)
        require(isXdelta(magic)) { "Not an xdelta / VCDIFF patch" }
        val hdr = input.byte()
        // A secondary compressor may be declared even if no window ends up using it.
        var secondary: String? = null
        if (hdr and 0x01 != 0) {
            secondary = when (val id = input.byte()) { 1 -> "DJW"; 2 -> "LZMA"; 16 -> "FGK"; else -> "#$id" }
        }
        if (hdr and 0x02 != 0) throw UnsupportedPatchException("This patch uses a custom VCDIFF code table, which RomBench doesn't support.")
        if (hdr and 0x04 != 0) { val n = input.varint(); require(n in 0..(1 shl 20)) { "Bad app header" }; input.bytes(n.toInt()) }

        var windows = 0; var checked = 0; var outPos = 0L
        while (true) {
            val wi = input.read()
            if (wi < 0) break
            var srcLen = 0L; var srcPos = 0L; var fromTarget = false
            if (wi and 0x03 == 0x03) throw IllegalArgumentException("Bad window flags")
            if (wi and 0x03 != 0) {
                srcLen = input.varint(); srcPos = input.varint()
                fromTarget = wi and 0x02 != 0
                val limit = if (fromTarget) outPos else src.length()
                require(srcLen >= 0 && srcPos >= 0 && srcPos + srcLen <= limit) {
                    if (fromTarget) "Patch refers to output that doesn't exist yet"
                    else "Base file is too small for this patch (it needs ${srcPos + srcLen} bytes, the file has ${src.length()}). Wrong base file?"
                }
            }
            input.varint() // length of the delta encoding
            val tgtLen = input.varint()
            require(tgtLen in 0..(256L shl 20)) { "Window too large" }
            val di = input.byte()
            if (di != 0) throw UnsupportedPatchException(
                "This patch uses xdelta ${secondary ?: "secondary"} compression, which RomBench can't apply yet. " +
                    "It can be remade without it using: xdelta3 -S none -e -s original patched patch.xdelta")
            val dataLen = input.varint().toInt(); val instLen = input.varint().toInt(); val addrLen = input.varint().toInt()
            require(dataLen >= 0 && instLen >= 0 && addrLen >= 0) { "Bad section sizes" }
            var adler: Long? = null
            if (wi and 0x04 != 0) { val a = input.bytes(4); adler = ((a[0].toLong() and 0xFF) shl 24) or ((a[1].toLong() and 0xFF) shl 16) or ((a[2].toLong() and 0xFF) shl 8) or (a[3].toLong() and 0xFF) }
            val data = input.bytes(dataLen); val inst = input.bytes(instLen); val addr = input.bytes(addrLen)

            // Source segment for COPYs below srcLen.
            val srcSeg = ByteArray(srcLen.toInt())
            if (srcLen > 0) {
                if (fromTarget) { out.seek(srcPos); out.readFully(srcSeg) } else { src.seek(srcPos); src.readFully(srcSeg) }
            }
            val target = ByteArray(tgtLen.toInt())
            decodeWindow(srcSeg, target, data, inst, addr)
            if (adler != null) {
                val a = Adler32().apply { update(target) }.value
                if (a != adler) throw IllegalArgumentException("Checksum mismatch in window ${windows + 1}: this patch was made for a different base file.")
                checked++
            }
            out.seek(outPos); out.write(target); outPos += target.size
            windows++
            progress()
        }
        require(windows > 0) { "Patch has no data" }
        return Result(windows, outPos, checked)
    }

    private class Cur(val b: ByteArray) { var p = 0
        fun byte(): Int { require(p < b.size) { "Patch window is corrupt" }; return b[p++].toInt() and 0xFF }
        fun varint(): Int { var v = 0L; repeat(5) { val x = byte(); v = (v shl 7) or (x and 0x7F).toLong(); if (x and 0x80 == 0) { require(v <= Int.MAX_VALUE) { "Bad number" }; return v.toInt() } }; throw IllegalArgumentException("Bad number in patch") }
    }

    private fun decodeWindow(srcSeg: ByteArray, target: ByteArray, dataB: ByteArray, instB: ByteArray, addrB: ByteArray) {
        val data = Cur(dataB); val inst = Cur(instB); val addr = Cur(addrB)
        val near = IntArray(S_NEAR); var nextSlot = 0; val same = IntArray(S_SAME * 256)
        val srcLen = srcSeg.size
        var t = 0
        fun doInst(type: Int, sizeIn: Int, mode: Int) {
            if (type == NOOP) return
            val size = if (sizeIn == 0) inst.varint() else sizeIn
            require(t + size <= target.size) { "Patch writes past the window" }
            when (type) {
                ADD -> { require(data.p + size <= dataB.size) { "Patch window is corrupt" }; System.arraycopy(dataB, data.p, target, t, size); data.p += size; t += size }
                RUN -> { val b = data.byte().toByte(); java.util.Arrays.fill(target, t, t + size, b); t += size }
                COPY -> {
                    val here = srcLen + t
                    val a = when {
                        mode == 0 -> addr.varint()
                        mode == 1 -> here - addr.varint()
                        mode < 2 + S_NEAR -> near[mode - 2] + addr.varint()
                        else -> same[(mode - 2 - S_NEAR) * 256 + addr.byte()]
                    }
                    require(a in 0 until here) { "Bad copy address" }
                    near[nextSlot] = a; nextSlot = (nextSlot + 1) % S_NEAR
                    same[a % (S_SAME * 256)] = a
                    for (k in 0 until size) {
                        val s = a + k
                        target[t++] = if (s < srcLen) srcSeg[s] else target[s - srcLen]
                    }
                }
            }
        }
        while (inst.p < instB.size) {
            val e = table[inst.byte()]
            doInst(e[0], e[1], e[2])
            doInst(e[3], e[4], e[5])
        }
        require(t == target.size) { "Patch window decoded to ${t} bytes, expected ${target.size}" }
    }
}
