package com.rombench.core

import com.rombench.core.inspector.DumpVerifier
import com.rombench.core.inspector.GameIdentityReader
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Synthetic data only. */
class IdentityAndDatTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun smdhTitlesAndIcon() {
        val s = ByteArray(0x36C0)
        "SMDH".toByteArray().copyInto(s)
        fun put(off: Int, t: String) = t.toByteArray(Charsets.UTF_16LE).copyInto(s, off)
        val en = 0x8 + 1 * 0x200
        put(en, "Short"); put(en + 0x80, "Long Name"); put(en + 0x180, "Publisher")
        // first icon pixel pure red in RGB565
        s[0x24C0] = 0x00; s[0x24C1] = 0xF8.toByte()
        val id = GameIdentityReader.parseSmdh(s)!!
        assertEquals("Long Name", id.title); assertEquals("Publisher", id.publisher)
        assertEquals(48, id.iconWidth); assertEquals(0xFFFF0000.toInt(), id.iconArgb!![0])
        assertNull(GameIdentityReader.parseSmdh(ByteArray(0x36C0)))
    }

    @Test
    fun paramSfo() {
        val keys = "DISC_ID\u0000TITLE\u0000\u0000\u0000".toByteArray()
        val v1 = "ULUS10041\u0000\u0000\u0000".toByteArray(); val v2 = "Test Game\u0000\u0000\u0000".toByteArray()
        val ents = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(0).putShort(0x0204).putInt(10).putInt(12).putInt(0)
            .putShort(8).putShort(0x0204).putInt(10).putInt(12).putInt(12).array()
        val hdr = java.nio.ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf(0, 'P'.code.toByte(), 'S'.code.toByte(), 'F'.code.toByte())).putInt(0x101)
            .putInt(20 + 32).putInt(20 + 32 + keys.size).putInt(2).array()
        val m = GameIdentityReader.parseSfo(hdr + ents + keys + v1 + v2)
        assertEquals("ULUS10041", m["DISC_ID"]); assertEquals("Test Game", m["TITLE"])
    }

    @Test
    fun rgb5a3() {
        val d = ByteArray(32); d[0] = 0xFC.toByte(); d[1] = 0x00 // opaque, r=31
        val px = GameIdentityReader.decodeRgb5a3(d, 0, 4, 4)
        assertEquals(0xFFFF0000.toInt(), px[0]); assertEquals(0, px[1] ushr 24) // second pixel: alpha 0
    }

    @Test
    fun datParsingImportAndVerify() {
        val rom = tmp.newFile("game.bin").apply { writeBytes(ByteArray(1000) { (it * 7).toByte() }) }
        val (crc, sha1) = DumpVerifier.hash(rom)
        val xml = """<?xml version="1.0"?><datafile><header><name>Test XML</name></header>
            <game name="Good &amp; Co (USA)"><rom name="good.bin" size="1000" crc="${crc.uppercase()}" sha1="${sha1.uppercase()}" serial="CTR-P-ABCD"/></game>
            <game name="Decoy"><rom name="d.bin" size="1000" crc="00000000" sha1="${"1".repeat(40)}"/></game></datafile>"""
        val cmp = "clrmamepro (\n\tname \"Test CMP\"\n)\n\ngame (\n\tname \"Other (Europe)\"\n\tserial \"ULUS-10041\"\n\trom ( name \"o.iso\" size 5 crc 12345678 sha1 ${"2".repeat(40)} )\n)\n"
        val (h1, e1) = DumpVerifier.parseDat(xml)
        assertEquals("Test XML", h1); assertEquals(2, e1.size); assertEquals("Good & Co (USA)", e1[0].game)
        val (h2, e2) = DumpVerifier.parseDat(cmp)
        assertEquals("Test CMP", h2); assertEquals("ULUS-10041", e2[0].serial)

        val lib = tmp.newFolder("lib")
        assertEquals(DumpVerifier.Result.NoDats, DumpVerifier.verify(rom, lib))
        DumpVerifier.importDat(tmp.newFile("a.dat").apply { writeText(xml) }, "a.dat", lib)
        DumpVerifier.importDat(tmp.newFile("b.dat").apply { writeText(cmp) }, "b.dat", lib)
        assertEquals(2, DumpVerifier.list(lib).size)
        val r = DumpVerifier.verify(rom, lib)
        assertTrue(r is DumpVerifier.Result.Match && r.game == "Good & Co (USA)")
        rom.writeBytes(ByteArray(1000))
        assertTrue(DumpVerifier.verify(rom, lib) is DumpVerifier.Result.NoMatch)
        rom.writeBytes(ByteArray(10))
        assertEquals(DumpVerifier.Result.NoSizeMatch, DumpVerifier.verify(rom, lib))
        assertEquals(listOf("Other (Europe)"), DumpVerifier.lookupSerial(lib, "ULUS10041"))
        assertEquals(listOf("Good & Co (USA)"), DumpVerifier.lookupSerial(lib, "ctr-p-abcd"))
    }
}
