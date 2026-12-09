package com.rombench.core.assets

import java.io.ByteArrayOutputStream

/**
 * Nintendo 3DS CWAV (.bcwav) decoder → 16-bit PCM WAV. Handles PCM8, PCM16 and DSP-ADPCM.
 * Files are recognised by the "CWAV" magic, whatever their extension (10-in-1 Arcade
 * Collection names them `.adpcm`).
 */
object CwavDecoder {

    class Info(
        val encoding: Int,
        val sampleRate: Int,
        val looping: Boolean,
        val loopStart: Int,
        val sampleCount: Int,
        val channels: Int
    ) {
        val encodingName get() = when (encoding) { 0 -> "PCM8"; 1 -> "PCM16"; 2 -> "DSP-ADPCM"; 3 -> "IMA-ADPCM"; else -> "unknown($encoding)" }
    }

    private class Channel(val dataOffset: Int, val coefs: ShortArray?)

    fun isCwav(d: ByteArray) = d.size >= 0x40 && d[0] == 'C'.code.toByte() && d[1] == 'W'.code.toByte() &&
        d[2] == 'A'.code.toByte() && d[3] == 'V'.code.toByte() &&
        (d[4].toInt() and 0xFF) == 0xFF && (d[5].toInt() and 0xFF) == 0xFE

    private fun parse(d: ByteArray): Pair<Info, List<Channel>> {
        require(isCwav(d)) { "Not a little-endian CWAV" }
        val blockCount = u16(d, 0x10)
        var infoOff = -1; var dataOff = -1; var dataSize = 0
        for (i in 0 until blockCount) {
            val e = 0x14 + i * 12
            require(e + 12 <= d.size) { "CWAV block table truncated" }
            val type = u16(d, e); val off = s32(d, e + 4); val size = s32(d, e + 8)
            if (type == 0x7000) infoOff = off
            if (type == 0x7001) { dataOff = off; dataSize = size }
        }
        require(infoOff in 0x14 until d.size - 0x20 && dataOff in 0x14 until d.size) { "CWAV missing INFO/DATA" }
        require(d[infoOff] == 'I'.code.toByte() && d[dataOff] == 'D'.code.toByte()) { "CWAV bad block magic" }
        val enc = d[infoOff + 8].toInt() and 0xFF
        val loop = d[infoOff + 9].toInt() != 0
        val rate = s32(d, infoOff + 0x0C)
        val loopStart = s32(d, infoOff + 0x10)
        val loopEnd = s32(d, infoOff + 0x14)
        val tableBase = infoOff + 0x1C
        val nch = s32(d, tableBase)
        require(nch in 1..8 && rate in 1000..192000 && loopEnd in 1..(64 * 1024 * 1024)) { "CWAV bad header values" }
        val chans = (0 until nch).map { c ->
            val ci = tableBase + s32(d, tableBase + 4 + c * 8 + 4)
            require(ci in 0..d.size - 20) { "CWAV channel info out of range" }
            val sampleOff = s32(d, ci + 4)
            val adpcmRefType = u16(d, ci + 8)
            val adpcmOff = s32(d, ci + 12)
            val dataStart = dataOff + 8 + sampleOff
            require(dataStart in 0..d.size) { "CWAV sample data out of range" }
            val coefs = if (enc == 2 && adpcmRefType == 0x0300) {
                val a = ci + adpcmOff
                require(a in 0..d.size - 32) { "CWAV ADPCM info out of range" }
                ShortArray(16) { i -> u16(d, a + i * 2).toShort() }
            } else null
            if (enc == 2) requireNotNull(coefs) { "CWAV DSP-ADPCM channel without coefficients" }
            Channel(dataStart, coefs)
        }
        require(dataSize > 0) { "CWAV empty DATA" }
        return Info(enc, rate, loop, loopStart, loopEnd, nch) to chans
    }

    fun readInfo(d: ByteArray): Info = parse(d).first

    fun toWav(d: ByteArray): ByteArray {
        val (info, chans) = parse(d)
        val n = info.sampleCount
        val pcm = chans.map { ch ->
            when (info.encoding) {
                2 -> decodeDsp(d, ch.dataOffset, ch.coefs!!, n)
                1 -> ShortArray(n) { i -> val o = ch.dataOffset + i * 2; require(o + 2 <= d.size) { "PCM16 truncated" }; u16(d, o).toShort() }
                0 -> ShortArray(n) { i -> val o = ch.dataOffset + i; require(o < d.size) { "PCM8 truncated" }; (d[o].toInt() shl 8).toShort() }
                else -> throw IllegalArgumentException("CWAV ${info.encodingName} not supported yet")
            }
        }
        return buildWav(pcm, info.sampleRate)
    }

    fun decodeDsp(d: ByteArray, start: Int, coefs: ShortArray, n: Int): ShortArray {
        val out = ShortArray(n)
        var h1 = 0; var h2 = 0; var p = start; var o = 0
        while (o < n) {
            require(p + 1 + (minOf(14, n - o) + 1) / 2 <= d.size) { "DSP-ADPCM data truncated" }
            val ps = d[p].toInt() and 0xFF
            val scale = 1 shl (ps and 0xF)
            val ci = (ps ushr 4) and 7
            val c1 = coefs[ci * 2].toInt(); val c2 = coefs[ci * 2 + 1].toInt()
            for (j in 0 until 14) {
                if (o >= n) break
                val byte = d[p + 1 + j / 2].toInt() and 0xFF
                var nib = if (j % 2 == 0) byte ushr 4 else byte and 0xF
                if (nib >= 8) nib -= 16
                var s = ((nib * scale) shl 11) + 1024 + c1 * h1 + c2 * h2
                s = s shr 11
                if (s > 32767) s = 32767 else if (s < -32768) s = -32768
                h2 = h1; h1 = s
                out[o++] = s.toShort()
            }
            p += 8
        }
        return out
    }

    fun buildWav(channels: List<ShortArray>, rate: Int): ByteArray {
        val nch = channels.size; val n = channels[0].size
        val dataBytes = n * nch * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        fun w32(v: Int) { out.write(v); out.write(v ushr 8); out.write(v ushr 16); out.write(v ushr 24) }
        fun w16(v: Int) { out.write(v); out.write(v ushr 8) }
        out.write("RIFF".toByteArray()); w32(36 + dataBytes); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); w32(16); w16(1); w16(nch); w32(rate); w32(rate * nch * 2); w16(nch * 2); w16(16)
        out.write("data".toByteArray()); w32(dataBytes)
        val buf = ByteArray(dataBytes); var o = 0
        for (i in 0 until n) for (c in 0 until nch) {
            val s = channels[c][i].toInt(); buf[o++] = s.toByte(); buf[o++] = (s ushr 8).toByte()
        }
        out.write(buf)
        return out.toByteArray()
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun s32(b: ByteArray, o: Int) = u16(b, o) or (u16(b, o + 2) shl 16)
}
