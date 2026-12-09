package com.rombench.core.assets

/**
 * Nintendo LZ10 / LZ11 decompressor (the "0x10"/"0x11" BIOS-style compression used on
 * DS/3DS). Every length and back-reference is bounds-checked so corrupt input throws
 * [IllegalArgumentException] instead of reading out of range.
 */
object Lz11 {

    class Result(val data: ByteArray, val endOffset: Int)

    fun isCompressedAt(src: ByteArray, offset: Int): Boolean =
        offset + 4 <= src.size && (src[offset].toInt() and 0xFF).let { it == 0x10 || it == 0x11 }

    fun decompress(src: ByteArray, offset: Int = 0, maxOutput: Int = 256 * 1024 * 1024): Result {
        require(offset + 4 <= src.size) { "LZ header truncated" }
        val type = src[offset].toInt() and 0xFF
        require(type == 0x10 || type == 0x11) { "Not LZ10/LZ11 data (type 0x%02X)".format(type) }
        var p = offset + 1
        var size = u24(src, p); p += 3
        if (size == 0) {
            require(p + 4 <= src.size) { "LZ extended size truncated" }
            size = u32(src, p); p += 4
        }
        require(size in 0..maxOutput) { "LZ output size $size out of range" }
        val out = ByteArray(size)
        var o = 0
        while (o < size) {
            require(p < src.size) { "LZ stream truncated" }
            val flags = src[p++].toInt() and 0xFF
            for (bit in 0 until 8) {
                if (o >= size) break
                if (flags and (0x80 ushr bit) == 0) {
                    require(p < src.size) { "LZ stream truncated" }
                    out[o++] = src[p++]
                } else {
                    var len: Int
                    var disp: Int
                    if (type == 0x10) {
                        require(p + 2 <= src.size) { "LZ stream truncated" }
                        val b0 = src[p].toInt() and 0xFF
                        val b1 = src[p + 1].toInt() and 0xFF
                        p += 2
                        len = (b0 ushr 4) + 3
                        disp = (((b0 and 0xF) shl 8) or b1) + 1
                    } else {
                        require(p < src.size) { "LZ stream truncated" }
                        val b0 = src[p].toInt() and 0xFF
                        when (b0 ushr 4) {
                            0 -> {
                                require(p + 3 <= src.size) { "LZ stream truncated" }
                                val b1 = src[p + 1].toInt() and 0xFF
                                val b2 = src[p + 2].toInt() and 0xFF
                                len = (((b0 and 0xF) shl 4) or (b1 ushr 4)) + 0x11
                                disp = (((b1 and 0xF) shl 8) or b2) + 1
                                p += 3
                            }
                            1 -> {
                                require(p + 4 <= src.size) { "LZ stream truncated" }
                                val b1 = src[p + 1].toInt() and 0xFF
                                val b2 = src[p + 2].toInt() and 0xFF
                                val b3 = src[p + 3].toInt() and 0xFF
                                len = (((b0 and 0xF) shl 12) or (b1 shl 4) or (b2 ushr 4)) + 0x111
                                disp = (((b2 and 0xF) shl 8) or b3) + 1
                                p += 4
                            }
                            else -> {
                                require(p + 2 <= src.size) { "LZ stream truncated" }
                                val b1 = src[p + 1].toInt() and 0xFF
                                len = (b0 ushr 4) + 1
                                disp = (((b0 and 0xF) shl 8) or b1) + 1
                                p += 2
                            }
                        }
                    }
                    require(disp <= o) { "LZ back-reference before start of output" }
                    if (len > size - o) len = size - o
                    repeat(len) {
                        out[o] = out[o - disp]
                        o++
                    }
                }
            }
        }
        return Result(out, p)
    }

    private fun u24(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16)

    private fun u32(b: ByteArray, o: Int) = u24(b, o) or ((b[o + 3].toInt() and 0xFF) shl 24)
}
