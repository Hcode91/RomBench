package com.rombench.core.patcher

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

data class BpsPatchResult(
    val outputBytes: ByteArray,
    val metadata: String,
    val sourceCrc32: Long,
    val targetCrc32: Long
)

/**
 * Pure-Kotlin BPS (Beat Patch System, "BPS1") applier with full CRC32 verification
 * for source ROM, patched target ROM, and patch integrity.
 */
object BpsPatcher {

    fun applyPatch(sourceBytes: ByteArray, patchBytes: ByteArray): BpsPatchResult {
        require(patchBytes.size >= 16 && patchBytes.copyOfRange(0, 4).decodeToString() == "BPS1") {
            "Invalid BPS patch: missing BPS1 header"
        }

        // Verify patch CRC32 (last 4 bytes cover everything before them)
        val footer = ByteBuffer.wrap(patchBytes, patchBytes.size - 12, 12).order(ByteOrder.LITTLE_ENDIAN)
        val expectedSourceCrc = footer.int.toLong() and 0xFFFFFFFFL
        val expectedTargetCrc = footer.int.toLong() and 0xFFFFFFFFL
        val expectedPatchCrc = footer.int.toLong() and 0xFFFFFFFFL

        val actualPatchCrc = crc32(patchBytes, 0, patchBytes.size - 4)
        require(actualPatchCrc == expectedPatchCrc) {
            "BPS patch file is corrupted (CRC mismatch: expected ${expectedPatchCrc.toString(16)}, got ${actualPatchCrc.toString(16)})"
        }

        val actualSourceCrc = crc32(sourceBytes, 0, sourceBytes.size)
        require(actualSourceCrc == expectedSourceCrc) {
            "Source ROM CRC32 mismatch (expected ${expectedSourceCrc.toString(16)}, got ${actualSourceCrc.toString(16)}). Ensure you selected the exact base ROM."
        }

        var pos = 4
        fun readVarInt(): Long {
            var data = 0L
            var shift = 1L
            while (true) {
                val x = patchBytes[pos++].toInt() and 0xFF
                data += (x and 0x7F).toLong() * shift
                if ((x and 0x80) != 0) break
                shift = shift shl 7
                data += shift
            }
            return data
        }

        val sourceSize = readVarInt().toInt()
        require(sourceBytes.size == sourceSize) {
            "Source ROM size mismatch: expected $sourceSize bytes, got ${sourceBytes.size}"
        }
        val targetSize = readVarInt().toInt()
        val metadataSize = readVarInt().toInt()
        val metadata = if (metadataSize > 0) {
            val m = patchBytes.copyOfRange(pos, pos + metadataSize).decodeToString()
            pos += metadataSize
            m
        } else {
            ""
        }

        val target = ByteArray(targetSize)
        var outputOffset = 0
        var sourceRelativeOffset = 0
        var targetRelativeOffset = 0
        val actionsEnd = patchBytes.size - 12

        while (pos < actionsEnd) {
            val command = readVarInt()
            val action = (command and 3L).toInt()
            val length = ((command ushr 2) + 1L).toInt()

            when (action) {
                0 -> { // SourceRead
                    System.arraycopy(sourceBytes, outputOffset, target, outputOffset, length)
                    outputOffset += length
                }
                1 -> { // TargetRead
                    System.arraycopy(patchBytes, pos, target, outputOffset, length)
                    pos += length
                    outputOffset += length
                }
                2 -> { // SourceCopy
                    val delta = readVarInt()
                    val signedDelta = if ((delta and 1L) != 0L) -(delta ushr 1).toInt() else (delta ushr 1).toInt()
                    sourceRelativeOffset += signedDelta
                    System.arraycopy(sourceBytes, sourceRelativeOffset, target, outputOffset, length)
                    sourceRelativeOffset += length
                    outputOffset += length
                }
                3 -> { // TargetCopy (byte-by-byte to support overlapping RLE copies)
                    val delta = readVarInt()
                    val signedDelta = if ((delta and 1L) != 0L) -(delta ushr 1).toInt() else (delta ushr 1).toInt()
                    targetRelativeOffset += signedDelta
                    repeat(length) {
                        target[outputOffset++] = target[targetRelativeOffset++]
                    }
                }
            }
        }

        val actualTargetCrc = crc32(target, 0, target.size)
        require(actualTargetCrc == expectedTargetCrc) {
            "Patched output CRC32 mismatch (expected ${expectedTargetCrc.toString(16)}, got ${actualTargetCrc.toString(16)})"
        }

        return BpsPatchResult(
            outputBytes = target,
            metadata = metadata,
            sourceCrc32 = actualSourceCrc,
            targetCrc32 = actualTargetCrc
        )
    }

    fun applyPatch(sourceFile: File, patchFile: File, outputFile: File): BpsPatchResult {
        val result = applyPatch(sourceFile.readBytes(), patchFile.readBytes())
        outputFile.parentFile?.mkdirs()
        outputFile.writeBytes(result.outputBytes)
        return result
    }

    fun crc32(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): Long {
        val crc = CRC32()
        crc.update(bytes, offset, length)
        return crc.value
    }
}
