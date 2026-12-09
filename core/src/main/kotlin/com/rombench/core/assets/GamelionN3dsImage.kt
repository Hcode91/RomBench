package com.rombench.core.assets

import com.rombench.core.textures.Pica200Format
import com.rombench.core.textures.Pica200TextureCodec

/**
 * Texture format used by Gamelion's "Claw" engine on 3DS (e.g. 10-in-1 Arcade Collection),
 * stored with the `.n3ds` extension.
 *
 * Layout (little-endian):
 * ```
 * 0x00  "N3DS"
 * 0x04  u32 texture width  (power of two)
 * 0x08  u32 texture height (power of two)
 * 0x0C  u32 image width    (visible area, top-left of the texture)
 * 0x10  u32 image height
 * 0x14  u32 bytes per pixel (3 = PICA RGB8, 4 = PICA RGBA8)
 * 0x18  LZ11-compressed PICA200 8x8 Morton-tiled pixel data, rows stored bottom-up
 * ```
 */
object GamelionN3dsImage {

    class Image(
        val textureWidth: Int,
        val textureHeight: Int,
        val width: Int,
        val height: Int,
        val bytesPerPixel: Int,
        /** Full texture, top-down, ARGB. */
        val argb: IntArray
    ) {
        fun cropArgb(w: Int = width, h: Int = height): IntArray {
            val out = IntArray(w * h)
            for (y in 0 until h) System.arraycopy(argb, y * textureWidth, out, y * w, w)
            return out
        }

        fun toPng(): ByteArray = PngWriter.encodeArgb(cropArgb(), width, height)
    }

    fun isN3ds(data: ByteArray): Boolean =
        data.size >= 0x1C && data[0] == 'N'.code.toByte() && data[1] == '3'.code.toByte() &&
            data[2] == 'D'.code.toByte() && data[3] == 'S'.code.toByte() &&
            (data[0x18].toInt() and 0xFF) == 0x11

    fun decode(data: ByteArray): Image {
        require(isN3ds(data)) { "Not a Gamelion N3DS texture" }
        val tw = u32(data, 4)
        val th = u32(data, 8)
        val w = u32(data, 12)
        val h = u32(data, 16)
        val bpp = u32(data, 20)
        require(tw in 8..4096 && th in 8..4096 && tw % 8 == 0 && th % 8 == 0) { "Bad texture size ${tw}x$th" }
        require(w in 1..tw && h in 1..th) { "Bad image size ${w}x$h" }
        val format = when (bpp) {
            3 -> Pica200Format.RGB8
            4 -> Pica200Format.RGBA8
            else -> throw IllegalArgumentException("Unsupported N3DS pixel size $bpp")
        }
        val lz = Lz11.decompress(data, 0x18, maxOutput = tw * th * 4)
        require(lz.data.size == tw * th * bpp) { "Pixel data size ${lz.data.size} != ${tw * th * bpp}" }
        val bottomUp = Pica200TextureCodec.decodeToArgb(lz.data, tw, th, format)
        val argb = IntArray(tw * th)
        for (y in 0 until th) System.arraycopy(bottomUp, (th - 1 - y) * tw, argb, y * tw, tw)
        return Image(tw, th, w, h, bpp, argb)
    }

    private fun u32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
}
