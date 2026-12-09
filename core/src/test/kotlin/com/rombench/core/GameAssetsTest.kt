package com.rombench.core

import com.rombench.core.assets.AssetPreviewer
import com.rombench.core.assets.ClawBinaryXml
import com.rombench.core.assets.ClawSpriteAtlas
import com.rombench.core.assets.CwavDecoder
import com.rombench.core.assets.GameAssetConverter
import com.rombench.core.assets.GamelionN3dsImage
import com.rombench.core.assets.Lz11
import com.rombench.core.textures.Pica200Format
import com.rombench.core.textures.Pica200TextureCodec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

/** Synthetic fixtures only, built from the documented layouts. No game data. */
class GameAssetsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun ByteArrayOutputStream.u8(v: Int) = write(v and 0xFF)
    private fun ByteArrayOutputStream.u16(v: Int) { u8(v); u8(v ushr 8) }
    private fun ByteArrayOutputStream.u32(v: Int) { u16(v); u16(v ushr 16) }

    /** LZ11 "compression" using only literals: valid stream any decoder must accept. */
    private fun lz11Literal(data: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.u8(0x11); o.u8(data.size); o.u8(data.size ushr 8); o.u8(data.size ushr 16)
        var i = 0
        while (i < data.size) {
            o.u8(0)
            for (k in 0 until 8) if (i < data.size) o.u8(data[i++].toInt())
        }
        return o.toByteArray()
    }

    @Test
    fun lz11BackReferences() {
        // "ABC" literals then a 3-byte-form copy (len 6, disp 3) → "ABCABCABC"
        val s = byteArrayOf(0x11, 9, 0, 0, 0x10, 'A'.code.toByte(), 'B'.code.toByte(), 'C'.code.toByte(), 0x50, 0x02)
        val r = Lz11.decompress(s)
        assertEquals("ABCABCABC", String(r.data))
        assertEquals(s.size, r.endOffset)
        // back-reference before start must fail cleanly
        assertThrows(IllegalArgumentException::class.java) {
            Lz11.decompress(byteArrayOf(0x11, 4, 0, 0, 0x80.toByte(), 0x30, 0x05))
        }
    }

    private fun buildN3ds(argbTopDown: IntArray, tw: Int, th: Int, w: Int, h: Int, bpp: Int): ByteArray {
        val bottomUp = IntArray(tw * th)
        for (y in 0 until th) System.arraycopy(argbTopDown, y * tw, bottomUp, (th - 1 - y) * tw, tw)
        val px = Pica200TextureCodec.encodeFromArgb(bottomUp, tw, th, if (bpp == 4) Pica200Format.RGBA8 else Pica200Format.RGB8)
        val o = ByteArrayOutputStream()
        o.write("N3DS".toByteArray()); o.u32(tw); o.u32(th); o.u32(w); o.u32(h); o.u32(bpp)
        o.write(lz11Literal(px))
        return o.toByteArray()
    }

    @Test
    fun n3dsDecodesFlipsAndCrops() {
        val tw = 16; val th = 8
        val src = IntArray(tw * th) { i -> (0xFF shl 24) or ((i % tw) * 15 shl 16) or ((i / tw) * 30 shl 8) or 0x40 }
        val img = GamelionN3dsImage.decode(buildN3ds(src, tw, th, 10, 5, 4))
        assertEquals(10, img.width); assertEquals(5, img.height)
        assertArrayEquals(src, img.argb)
        val crop = img.cropArgb()
        assertEquals(src[4 * tw + 9], crop[4 * 10 + 9])
        val png = img.toPng()
        assertEquals(0x89.toByte(), png[0]); assertEquals('P'.code.toByte(), png[1])

        val rgb = GamelionN3dsImage.decode(buildN3ds(src, tw, th, tw, th, 3))
        assertArrayEquals(src, rgb.argb)
    }

    private fun buildCwav(encoding: Int, rate: Int, channels: List<ByteArray>, samples: Int, coefs: ShortArray?): ByteArray {
        val nch = channels.size
        val chInfoSize = 20
        val adpcmSize = if (encoding == 2) 0x2E + 2 else 0
        val infoBody = ByteArrayOutputStream()
        // INFO block
        val refTable = 4 + nch * 8
        infoBody.u8(encoding); infoBody.u8(0); infoBody.u16(0)
        infoBody.u32(rate); infoBody.u32(0); infoBody.u32(samples); infoBody.u32(0)
        infoBody.u32(nch)
        for (c in 0 until nch) { infoBody.u16(0x7100); infoBody.u16(0); infoBody.u32(refTable + c * (chInfoSize + adpcmSize)) }
        var dataOff = 0
        for (c in 0 until nch) {
            infoBody.u16(0x1F00); infoBody.u16(0); infoBody.u32(dataOff)
            if (encoding == 2) { infoBody.u16(0x0300); infoBody.u16(0); infoBody.u32(chInfoSize) } else { infoBody.u16(0); infoBody.u16(0); infoBody.u32(-1) }
            infoBody.u32(0)
            if (encoding == 2) { coefs!!.forEach { infoBody.u16(it.toInt()) }; repeat(adpcmSize - 32) { infoBody.u8(0) } }
            dataOff += channels[c].size
        }
        val info = infoBody.toByteArray()
        val infoBlockSize = 8 + info.size
        val dataBlockStart = 0x40 + infoBlockSize
        val dataBlockSize = 8 + channels.sumOf { it.size }
        val o = ByteArrayOutputStream()
        o.write("CWAV".toByteArray()); o.u8(0xFF); o.u8(0xFE); o.u16(0x40); o.u32(0x02010000)
        o.u32(dataBlockStart + dataBlockSize); o.u16(2); o.u16(0)
        o.u16(0x7000); o.u16(0); o.u32(0x40); o.u32(infoBlockSize)
        o.u16(0x7001); o.u16(0); o.u32(dataBlockStart); o.u32(dataBlockSize)
        while (o.size() < 0x40) o.u8(0)
        o.write("INFO".toByteArray()); o.u32(infoBlockSize); o.write(info)
        o.write("DATA".toByteArray()); o.u32(dataBlockSize); channels.forEach { o.write(it) }
        return o.toByteArray()
    }

    @Test
    fun cwavPcm16AndDspAdpcm() {
        val pcm = ByteArrayOutputStream().apply { u16(1000); u16(-2000); u16(3000) }.toByteArray()
        val wav = CwavDecoder.toWav(buildCwav(1, 22050, listOf(pcm), 3, null))
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(22050, (wav[24].toInt() and 0xFF) or ((wav[25].toInt() and 0xFF) shl 8))
        assertArrayEquals(pcm, wav.copyOfRange(44, 50))

        // DSP frame: header 0x01 (coef set 0, scale 2), nibbles 1,-1,7,-8 then zeros.
        // With zero coefficients each sample = nibble * scale.
        val frame = byteArrayOf(0x01, 0x1F, 0x78, 0, 0, 0, 0, 0)
        val d = buildCwav(2, 32000, listOf(frame, frame), 4, ShortArray(16))
        val info = CwavDecoder.readInfo(d)
        assertEquals(2, info.channels); assertEquals(4, info.sampleCount)
        val out = CwavDecoder.toWav(d)
        val s = (0 until 8).map { i -> ((out[44 + i * 2].toInt() and 0xFF) or (out[45 + i * 2].toInt() shl 8)).toShort().toInt() }
        assertEquals(listOf(2, 2, -2, -2, 14, 14, -16, -16), s)
    }

    @Test
    fun binaryXmlRoundTrip() {
        val strings = listOf("", "strings", "string", "id", "HELLO", "Hi & <bye>")
        val table = ByteArrayOutputStream(); val off = HashMap<String, Int>()
        strings.forEach { off[it] = table.size(); table.write(it.toByteArray()); table.u8(0) }
        val o = ByteArrayOutputStream()
        o.u32(table.size()); o.write(table.toByteArray()); o.u32(2)
        o.u8(1); o.u32(off["strings"]!!); o.u32(0); o.u32(0); o.u32(0)
        o.u8(1); o.u32(off["string"]!!); o.u32(5); o.u32(2); o.u32(0)
        o.u8(2); o.u8(1); o.u32(off["id"]!!); o.u32(off["HELLO"]!!)
        o.u8(3); o.u32(off["Hi & <bye>"]!!)
        o.u8(4); o.u8(4)
        val d = o.toByteArray()
        assertTrue(ClawBinaryXml.looksLikeBinaryXml(d))
        val xml = ClawBinaryXml.toXml(d)
        assertTrue(xml, xml.contains("<string id=\"HELLO\">Hi &amp; &lt;bye&gt;</string>"))
        assertTrue(xml.trim().endsWith("</strings>"))
        assertThrows(IllegalArgumentException::class.java) { ClawBinaryXml.toXml(d.copyOf(d.size - 1)) }
    }

    @Test
    fun spriteAtlasComposesRotatedPieces() {
        // 8x8 atlas; pixel value encodes its coordinates.
        val argb = IntArray(64) { i -> (0xFF shl 24) or i }
        val atlas = GamelionN3dsImage.Image(8, 8, 8, 8, 4, argb)
        val o = ByteArrayOutputStream()
        val name = "Game/thing.png"
        o.u16(name.length); o.write(name.toByteArray()); o.u32(2); o.u32(5); o.u32(2)
        // piece 1: plain 2x2 from (0,0) to (0,0)
        o.u8(0); o.u32(0); o.u32(0); o.u32(0); o.u32(0); o.u32(2); o.u32(2)
        // piece 2: rotated 3x2 (stored as 2 wide x 3 tall at (4,4)) placed at (2,0)
        o.u8(1); o.u32(4); o.u32(4); o.u32(2); o.u32(0); o.u32(3); o.u32(2)
        val sprites = ClawSpriteAtlas.parse(o.toByteArray())
        assertEquals(1, sprites.size)
        val img = ClawSpriteAtlas.compose(sprites[0], atlas)
        fun at(x: Int, y: Int) = img[y * 5 + x] and 0xFFFFFF
        assertEquals(0, at(0, 0)); assertEquals(9, at(1, 1))
        // rotated piece: dest (xx,yy) ← atlas (4 + (2-1-yy), 4 + xx)
        assertEquals(4 * 8 + 5, at(2, 0)); assertEquals(5 * 8 + 5, at(3, 0)); assertEquals(6 * 8 + 4, at(4, 1))
        assertTrue(ClawSpriteAtlas.toJson(sprites).contains("\"rotated\": true"))
    }

    @Test
    fun converterWalksFolder() {
        val inDir = tmp.newFolder("romfs")
        val src = IntArray(64) { 0xFF112233.toInt() }
        File(inDir, "Game").mkdirs()
        File(inDir, "Game/tex.n3ds").writeBytes(buildN3ds(src, 8, 8, 4, 4, 4))
        File(inDir, "Game/level01.lvl").writeText("1 2 3\r\n4 5 6\r\n")
        File(inDir, "blob.dat").writeBytes(byteArrayOf(0, 1, 2, 3, 0, 0, 9))
        File(inDir, "broken.n3ds").writeBytes("N3DS".toByteArray() + ByteArray(20) + byteArrayOf(0x11, 0x7F, 0x7F, 0x7F))
        val outDir = tmp.newFolder("out")
        val s = GameAssetConverter.convertDirectory(inDir, outDir)
        assertEquals(1, s.count(GameAssetConverter.Kind.TEXTURE))
        assertEquals(1, s.count(GameAssetConverter.Kind.TEXT))
        assertEquals(1, s.count(GameAssetConverter.Kind.RAW))
        assertEquals(1, s.count(GameAssetConverter.Kind.FAILED))
        assertTrue(File(outDir, "Game/tex.png").isFile)
        assertTrue(File(outDir, "Game/level01.lvl.txt").isFile)
        assertTrue(File(outDir, "REPORT.txt").readText().contains("broken.n3ds"))
    }

    @Test
    fun previewerPicksTheRightView() {
        val src = IntArray(64) { 0xFF445566.toInt() }
        val tex = buildN3ds(src, 8, 8, 3, 2, 4)
        val img = AssetPreviewer.preview("a.n3ds", tex)
        assertTrue(img is AssetPreviewer.Preview.Image)
        assertEquals(3, (img as AssetPreviewer.Preview.Image).width)
        assertEquals(AssetPreviewer.Category.IMAGE, AssetPreviewer.categorize("a.n3ds", tex.copyOf(0x40)))

        assertTrue(AssetPreviewer.preview("level01.lvl", "1 2\r\n3 4".toByteArray()) is AssetPreviewer.Preview.Text)
        val hex = AssetPreviewer.preview("x.dat", byteArrayOf(0, 1, 2, 0x41))
        assertTrue(hex is AssetPreviewer.Preview.Hex)
        assertTrue((hex as AssetPreviewer.Preview.Hex).dump.startsWith("000000  00 01 02 41"))

        // Corrupt texture falls back to a hex view with the reason, never throws.
        val bad = "N3DS".toByteArray() + ByteArray(20) + byteArrayOf(0x11, 0x7F, 0x7F, 0x7F)
        val p = AssetPreviewer.preview("bad.n3ds", bad)
        assertTrue(p is AssetPreviewer.Preview.Hex && p.info.startsWith("Could not decode"))
    }
}
