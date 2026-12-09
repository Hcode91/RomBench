package com.rombench.core.textures

enum class Pica200Format(val bytesPerPixel: Int, val label: String) {
    RGBA8(4, "RGBA8888 (32-bit)"),
    RGB8(3, "RGB888 (24-bit)"),
    RGBA5551(2, "RGBA5551 (16-bit)"),
    RGB565(2, "RGB565 (16-bit)"),
    RGBA4444(2, "RGBA4444 (16-bit)"),
    LA8(2, "LA88 (Luminance+Alpha)"),
    A8(1, "A8 (Alpha only)")
}

/**
 * Decodes and encodes Nintendo 3DS PICA200 8x8 Morton-swizzled textures
 * to/from standard linear ARGB_8888 integer pixel arrays.
 */
object Pica200TextureCodec {

    // 8x8 Morton (Z-order) lookup table for PICA200 tiled textures
    private val MORTON_LUT = intArrayOf(
        0, 1, 4, 5, 16, 17, 20, 21,
        2, 3, 6, 7, 18, 19, 22, 23,
        8, 9, 12, 13, 24, 25, 28, 29,
        10, 11, 14, 15, 26, 27, 30, 31,
        32, 33, 36, 37, 48, 49, 52, 53,
        34, 35, 38, 39, 50, 51, 54, 55,
        40, 41, 44, 45, 56, 57, 60, 61,
        42, 43, 46, 47, 58, 59, 62, 63
    )

    fun decodeToArgb(data: ByteArray, width: Int, height: Int, format: Pica200Format): IntArray {
        require(width > 0 && height > 0) { "Dimensions must be positive" }
        require(width % 8 == 0 && height % 8 == 0) {
            "PICA200 tiled textures require dimensions divisible by 8 (got ${width}x${height})"
        }
        val bpp = format.bytesPerPixel
        val expectedBytes = width * height * bpp
        require(data.size >= expectedBytes) {
            "Buffer too small: got ${data.size} bytes, expected at least $expectedBytes"
        }

        val argb = IntArray(width * height)
        val tilesX = width / 8
        val tilesY = height / 8

        var tileIndex = 0
        for (ty in 0 until tilesY) {
            for (tx in 0 until tilesX) {
                val tileBaseOffset = tileIndex * 64 * bpp
                for (py in 0 until 8) {
                    for (px in 0 until 8) {
                        val mortonIdx = MORTON_LUT[py * 8 + px]
                        val srcOff = tileBaseOffset + mortonIdx * bpp
                        val dstIdx = (ty * 8 + py) * width + (tx * 8 + px)
                        argb[dstIdx] = decodePixel(data, srcOff, format)
                    }
                }
                tileIndex++
            }
        }
        return argb
    }

    fun encodeFromArgb(argb: IntArray, width: Int, height: Int, format: Pica200Format): ByteArray {
        require(width > 0 && height > 0) { "Dimensions must be positive" }
        require(width % 8 == 0 && height % 8 == 0) {
            "PICA200 tiled textures require dimensions divisible by 8 (got ${width}x${height})"
        }
        require(argb.size >= width * height) { "Pixel array too small for ${width}x${height}" }

        val bpp = format.bytesPerPixel
        val output = ByteArray(width * height * bpp)
        val tilesX = width / 8
        val tilesY = height / 8

        var tileIndex = 0
        for (ty in 0 until tilesY) {
            for (tx in 0 until tilesX) {
                val tileBaseOffset = tileIndex * 64 * bpp
                for (py in 0 until 8) {
                    for (px in 0 until 8) {
                        val mortonIdx = MORTON_LUT[py * 8 + px]
                        val dstOff = tileBaseOffset + mortonIdx * bpp
                        val pixel = argb[(ty * 8 + py) * width + (tx * 8 + px)]
                        encodePixel(pixel, output, dstOff, format)
                    }
                }
                tileIndex++
            }
        }
        return output
    }

    private fun decodePixel(data: ByteArray, offset: Int, format: Pica200Format): Int {
        return when (format) {
            Pica200Format.RGBA8 -> {
                // PICA200 stores RGBA8 in ABGR byte order (A, B, G, R)
                val a = data[offset].toInt() and 0xFF
                val b = data[offset + 1].toInt() and 0xFF
                val g = data[offset + 2].toInt() and 0xFF
                val r = data[offset + 3].toInt() and 0xFF
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            Pica200Format.RGB8 -> {
                val b = data[offset].toInt() and 0xFF
                val g = data[offset + 1].toInt() and 0xFF
                val r = data[offset + 2].toInt() and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            Pica200Format.RGB565 -> {
                val v = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
                val r = (((v ushr 11) and 0x1F) * 255) / 31
                val g = (((v ushr 5) and 0x3F) * 255) / 63
                val b = ((v and 0x1F) * 255) / 31
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            Pica200Format.RGBA5551 -> {
                val v = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
                val r = (((v ushr 11) and 0x1F) * 255) / 31
                val g = (((v ushr 6) and 0x1F) * 255) / 31
                val b = (((v ushr 1) and 0x1F) * 255) / 31
                val a = if ((v and 1) != 0) 255 else 0
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            Pica200Format.RGBA4444 -> {
                val v = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
                val r = ((v ushr 12) and 0xF) * 17
                val g = ((v ushr 8) and 0xF) * 17
                val b = ((v ushr 4) and 0xF) * 17
                val a = (v and 0xF) * 17
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            Pica200Format.LA8 -> {
                val a = data[offset].toInt() and 0xFF
                val l = data[offset + 1].toInt() and 0xFF
                (a shl 24) or (l shl 16) or (l shl 8) or l
            }
            Pica200Format.A8 -> {
                val a = data[offset].toInt() and 0xFF
                (a shl 24) or 0x00FFFFFF
            }
        }
    }

    private fun encodePixel(argb: Int, out: ByteArray, offset: Int, format: Pica200Format) {
        val a = (argb ushr 24) and 0xFF
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF

        when (format) {
            Pica200Format.RGBA8 -> {
                out[offset] = a.toByte()
                out[offset + 1] = b.toByte()
                out[offset + 2] = g.toByte()
                out[offset + 3] = r.toByte()
            }
            Pica200Format.RGB8 -> {
                out[offset] = b.toByte()
                out[offset + 1] = g.toByte()
                out[offset + 2] = r.toByte()
            }
            Pica200Format.RGB565 -> {
                val r5 = (r * 31 + 127) / 255
                val g6 = (g * 63 + 127) / 255
                val b5 = (b * 31 + 127) / 255
                val v = (r5 shl 11) or (g6 shl 5) or b5
                out[offset] = (v and 0xFF).toByte()
                out[offset + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            Pica200Format.RGBA5551 -> {
                val r5 = (r * 31 + 127) / 255
                val g5 = (g * 31 + 127) / 255
                val b5 = (b * 31 + 127) / 255
                val a1 = if (a >= 128) 1 else 0
                val v = (r5 shl 11) or (g5 shl 6) or (b5 shl 1) or a1
                out[offset] = (v and 0xFF).toByte()
                out[offset + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            Pica200Format.RGBA4444 -> {
                val r4 = (r * 15 + 127) / 255
                val g4 = (g * 15 + 127) / 255
                val b4 = (b * 15 + 127) / 255
                val a4 = (a * 15 + 127) / 255
                val v = (r4 shl 12) or (g4 shl 8) or (b4 shl 4) or a4
                out[offset] = (v and 0xFF).toByte()
                out[offset + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            Pica200Format.LA8 -> {
                val l = (r * 299 + g * 587 + b * 114) / 1000
                out[offset] = a.toByte()
                out[offset + 1] = l.toByte()
            }
            Pica200Format.A8 -> {
                out[offset] = a.toByte()
            }
        }
    }
}
