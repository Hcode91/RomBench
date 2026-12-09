package com.rombench.core.assets

/**
 * Sprite atlas index used by Gamelion's Claw engine (`asteroids.bin` next to `asteroids.n3ds`).
 *
 * Repeated until EOF:
 * ```
 * u16 nameLength, name (e.g. "Asteroids/coin.png")
 * u32 pieceCount, u32 spriteWidth, u32 spriteHeight
 * pieceCount x { u8 rotated, s32 atlasX, s32 atlasY, s32 offsetX, s32 offsetY, s32 width, s32 height }
 * ```
 * Each sprite is rebuilt by pasting its pieces at (offsetX, offsetY). A rotated piece is stored
 * turned 90° clockwise in the atlas (it occupies height x width there).
 */
object ClawSpriteAtlas {

    data class Piece(val rotated: Boolean, val x: Int, val y: Int, val offX: Int, val offY: Int, val w: Int, val h: Int)
    data class Sprite(val name: String, val width: Int, val height: Int, val pieces: List<Piece>)

    fun parse(d: ByteArray): List<Sprite> {
        val out = ArrayList<Sprite>()
        var p = 0
        while (p < d.size) {
            require(p + 2 <= d.size) { "Atlas truncated" }
            val len = u16(d, p); p += 2
            require(len in 1..512 && p + len + 12 <= d.size) { "Bad sprite name length" }
            val name = String(d, p, len, Charsets.UTF_8); p += len
            require(name.all { it.code in 0x20..0x7E }) { "Sprite name is not text" }
            val count = s32(d, p); val w = s32(d, p + 4); val h = s32(d, p + 8); p += 12
            require(count in 0..4096 && w in 0..8192 && h in 0..8192) { "Bad sprite header" }
            require(p + count * 25 <= d.size) { "Pieces truncated" }
            val pieces = (0 until count).map {
                val pc = Piece(
                    d[p].toInt() != 0, s32(d, p + 1), s32(d, p + 5), s32(d, p + 9), s32(d, p + 13), s32(d, p + 17), s32(d, p + 21)
                )
                p += 25
                pc
            }
            out += Sprite(name, w, h, pieces)
        }
        require(out.isNotEmpty()) { "Empty atlas" }
        return out
    }

    fun looksLikeAtlas(d: ByteArray): Boolean = runCatching { parse(d).isNotEmpty() }.getOrDefault(false)

    /** Rebuilds one sprite from the decoded atlas texture. Pieces outside the texture are skipped. */
    fun compose(sprite: Sprite, atlas: GamelionN3dsImage.Image): IntArray {
        val out = IntArray(sprite.width * sprite.height)
        val tw = atlas.textureWidth; val th = atlas.textureHeight
        for (pc in sprite.pieces) {
            for (yy in 0 until pc.h) for (xx in 0 until pc.w) {
                // Rotated pieces: undo a 90° clockwise turn (source region is h wide, w tall).
                val sx = if (pc.rotated) pc.x + (pc.h - 1 - yy) else pc.x + xx
                val sy = if (pc.rotated) pc.y + xx else pc.y + yy
                val dx = pc.offX + xx; val dy = pc.offY + yy
                if (sx !in 0 until tw || sy !in 0 until th || dx !in 0 until sprite.width || dy !in 0 until sprite.height) continue
                out[dy * sprite.width + dx] = atlas.argb[sy * tw + sx]
            }
        }
        return out
    }

    fun toJson(sprites: List<Sprite>): String = buildString {
        append("[\n")
        sprites.forEachIndexed { i, s ->
            append("  {\"name\": \"").append(s.name.replace("\\", "\\\\").replace("\"", "\\\""))
                .append("\", \"width\": ").append(s.width).append(", \"height\": ").append(s.height).append(", \"pieces\": [")
            s.pieces.forEachIndexed { j, p ->
                if (j > 0) append(", ")
                append("{\"rotated\": ${p.rotated}, \"x\": ${p.x}, \"y\": ${p.y}, \"offsetX\": ${p.offX}, \"offsetY\": ${p.offY}, \"width\": ${p.w}, \"height\": ${p.h}}")
            }
            append("]}").append(if (i < sprites.lastIndex) ",\n" else "\n")
        }
        append("]\n")
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun s32(b: ByteArray, o: Int) = u16(b, o) or (u16(b, o + 2) shl 16)
}
