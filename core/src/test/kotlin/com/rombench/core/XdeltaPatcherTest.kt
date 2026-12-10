package com.rombench.core

import com.rombench.core.patcher.XdeltaPatcher
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.Adler32

/** A VCDIFF patch hand-assembled from RFC 3284 (default code table). */
class XdeltaPatcherTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun patch(target: ByteArray, adler: Long = Adler32().apply { update(target) }.value, secondaryInWindow: Boolean = false): ByteArray {
        val data = "xyz".toByteArray()
        // COPY 4 @0 (SELF, code 20) | ADD 2 (code 3) | RUN size 0 + varint 5 (code 0) | COPY 4 HERE (code 36)
        val inst = byteArrayOf(20, 3, 0, 5, 36)
        val addr = byteArrayOf(0, 15) // SELF 0; HERE: (8 + 11) - 4 = 15
        val body = ByteArrayOutputStream().apply {
            write(target.size); write(if (secondaryInWindow) 1 else 0); write(data.size); write(inst.size); write(addr.size)
            write((adler ushr 24).toInt()); write((adler ushr 16).toInt()); write((adler ushr 8).toInt()); write(adler.toInt())
            write(data); write(inst); write(addr)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write(byteArrayOf(0xD6.toByte(), 0xC3.toByte(), 0xC4.toByte(), 0))
            write(0x05); write(2) // secondary (LZMA) declared + app header
            write(2); write("hi".toByteArray())
            write(0x05); write(8); write(0) // VCD_SOURCE | VCD_ADLER32, source 8 bytes @0
            write(body.size); write(body)
        }.toByteArray()
    }

    @Test
    fun appliesCopyAddRunAndChecksSum() {
        val src = tmp.newFile("src").apply { writeText("ABCDEFGH") }
        val expected = "ABCDxyzzzzzEFGH".toByteArray()
        val p = tmp.newFile("p.xdelta").apply { writeBytes(patch(expected)) }
        val out = tmp.newFile("out")
        val r = XdeltaPatcher.apply(src, p, out)
        assertArrayEquals(expected, out.readBytes())
        assertEquals(1, r.windows); assertEquals(1, r.checksummedWindows)
        assertTrue(XdeltaPatcher.isXdelta(p.readBytes()))

        // wrong base file -> Adler-32 mismatch
        src.writeText("ABCDEFGX")
        val e = assertThrows(IllegalArgumentException::class.java) { XdeltaPatcher.apply(src, p, out) }
        assertTrue(e.message!!.contains("different base file"))
        // base too small
        src.writeText("ABC")
        assertThrows(IllegalArgumentException::class.java) { XdeltaPatcher.apply(src, p, out) }
    }

    @Test
    fun secondaryCompressionIsRefusedClearly() {
        val src = tmp.newFile("src").apply { writeText("ABCDEFGH") }
        val p = tmp.newFile("p.xdelta").apply { writeBytes(patch("ABCDxyzzzzzEFGH".toByteArray(), secondaryInWindow = true)) }
        val e = assertThrows(XdeltaPatcher.UnsupportedPatchException::class.java) { XdeltaPatcher.apply(src, p, tmp.newFile("o")) }
        assertTrue(e.message!!.contains("LZMA"))
    }
}
