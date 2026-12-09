package com.rombench.core.patcher

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Pure-Kotlin IPS (International Patching System) patcher supporting
 * standard records, RLE hunks, and optional 3-byte truncation.
 */
object IpsPatcher {
    private val MAGIC = "PATCH".toByteArray(Charsets.US_ASCII)
    private val EOF_MARKER = "EOF".toByteArray(Charsets.US_ASCII)

    fun applyPatch(sourceBytes: ByteArray, patchBytes: ByteArray): ByteArray {
        require(patchBytes.size >= 8 && patchBytes.copyOfRange(0, 5).contentEquals(MAGIC)) {
            "Invalid IPS patch: missing PATCH header"
        }

        var output = sourceBytes.copyOf()
        var pos = 5

        while (pos + 3 <= patchBytes.size) {
            if (patchBytes[pos] == EOF_MARKER[0] &&
                patchBytes[pos + 1] == EOF_MARKER[1] &&
                patchBytes[pos + 2] == EOF_MARKER[2]
            ) {
                pos += 3
                // Optional 3-byte truncation length after EOF
                if (pos + 3 == patchBytes.size) {
                    val truncSize = readUInt24BE(patchBytes, pos)
                    if (truncSize < output.size) {
                        output = output.copyOf(truncSize)
                    }
                }
                return output
            }

            require(pos + 5 <= patchBytes.size) { "Unexpected end of IPS patch at offset $pos" }
            val targetOffset = readUInt24BE(patchBytes, pos)
            pos += 3
            val length = readUInt16BE(patchBytes, pos)
            pos += 2

            if (length == 0) {
                // RLE hunk
                require(pos + 3 <= patchBytes.size) { "Truncated IPS RLE hunk at offset $pos" }
                val rleSize = readUInt16BE(patchBytes, pos)
                val rleByte = patchBytes[pos + 2]
                pos += 3

                val needed = targetOffset + rleSize
                if (needed > output.size) {
                    output = output.copyOf(needed)
                }
                output.fill(rleByte, targetOffset, needed)
            } else {
                require(pos + length <= patchBytes.size) { "Truncated IPS data hunk at offset $pos" }
                val needed = targetOffset + length
                if (needed > output.size) {
                    output = output.copyOf(needed)
                }
                System.arraycopy(patchBytes, pos, output, targetOffset, length)
                pos += length
            }
        }

        throw IllegalArgumentException("Invalid IPS patch: missing EOF marker")
    }

    fun applyPatch(sourceFile: File, patchFile: File, outputFile: File) {
        val patched = applyPatch(sourceFile.readBytes(), patchFile.readBytes())
        outputFile.parentFile?.mkdirs()
        outputFile.writeBytes(patched)
    }

    fun createPatch(originalBytes: ByteArray, modifiedBytes: ByteArray): ByteArray {
        require(modifiedBytes.size <= 0xFFFFFF) {
            "IPS format only supports files up to 16 MB; use BPS for larger ROMs"
        }
        val out = ByteArrayOutputStream()
        out.write(MAGIC)

        var i = 0
        while (i < modifiedBytes.size) {
            val origByte = if (i < originalBytes.size) originalBytes[i] else 0
            if (modifiedBytes[i] != origByte || i >= originalBytes.size) {
                var start = i
                // Avoid writing 0x454F46 ("EOF") as an offset
                if (start == 0x454F46 && start > 0) start--

                var end = i + 1
                while (end < modifiedBytes.size && (end - start) < 0xFFFF) {
                    val o = if (end < originalBytes.size) originalBytes[end] else 0
                    if (modifiedBytes[end] != o || end >= originalBytes.size) {
                        end++
                    } else {
                        // Look ahead up to 5 bytes to merge nearby hunks
                        var nextDiff = -1
                        for (k in 1..5) {
                            if (end + k < modifiedBytes.size) {
                                val ko = if (end + k < originalBytes.size) originalBytes[end + k] else 0
                                if (modifiedBytes[end + k] != ko) {
                                    nextDiff = end + k
                                    break
                                }
                            }
                        }
                        if (nextDiff != -1 && (nextDiff - start) < 0xFFFF) {
                            end = nextDiff + 1
                        } else {
                            break
                        }
                    }
                }

                val len = end - start
                writeUInt24BE(out, start)
                writeUInt16BE(out, len)
                out.write(modifiedBytes, start, len)
                i = end
            } else {
                i++
            }
        }

        out.write(EOF_MARKER)
        if (modifiedBytes.size < originalBytes.size) {
            writeUInt24BE(out, modifiedBytes.size)
        }
        return out.toByteArray()
    }

    private fun readUInt24BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 16) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            (b[off + 2].toInt() and 0xFF)

    private fun readUInt16BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun writeUInt24BE(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeUInt16BE(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }
}
