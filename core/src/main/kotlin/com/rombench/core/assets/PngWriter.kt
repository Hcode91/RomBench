package com.rombench.core.assets

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Minimal pure-JVM PNG encoder (RGBA, 8-bit) so the core module needs no Android or AWT APIs. */
object PngWriter {

    fun encodeArgb(argb: IntArray, width: Int, height: Int): ByteArray {
        require(width > 0 && height > 0 && argb.size >= width * height) { "Bad image size ${width}x$height" }
        val raw = ByteArray(height * (1 + width * 4))
        var o = 0
        for (y in 0 until height) {
            raw[o++] = 0 // filter: none
            val row = y * width
            for (x in 0 until width) {
                val c = argb[row + x]
                raw[o++] = (c ushr 16).toByte()
                raw[o++] = (c ushr 8).toByte()
                raw[o++] = c.toByte()
                raw[o++] = (c ushr 24).toByte()
            }
        }
        val idat = ByteArrayOutputStream()
        DeflaterOutputStream(idat, Deflater(6)).use { it.write(raw) }

        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        val ihdr = ByteArrayOutputStream().also {
            DataOutputStream(it).apply {
                writeInt(width); writeInt(height)
                writeByte(8); writeByte(6); writeByte(0); writeByte(0); writeByte(0)
            }
        }.toByteArray()
        chunk(out, "IHDR", ihdr)
        chunk(out, "IDAT", idat.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val d = DataOutputStream(out)
        d.writeInt(data.size)
        val t = type.toByteArray(Charsets.US_ASCII)
        d.write(t); d.write(data)
        val crc = CRC32().apply { update(t); update(data) }
        d.writeInt(crc.value.toInt())
    }
}
