package com.rombench.core.converter

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.Inflater

data class CsoResult(
    val inputSizeBytes: Long,
    val outputSizeBytes: Long,
    val totalBlocks: Int
)

object CsoConverter {
    private const val BLOCK_SIZE = 2048
    private const val HEADER_SIZE = 24
    private const val UNCOMPRESSED_BIT = 0x80000000.toInt()

    fun compressIsoToCso(
        isoFile: File,
        csoOutput: File,
        compressionLevel: Int = 6,
        listener: ProgressListener? = null
    ): CsoResult {
        require(isoFile.exists() && isoFile.isFile) { "Input ISO not found: ${isoFile.absolutePath}" }
        val totalSize = isoFile.length()
        require(totalSize > 0) { "Input ISO is empty" }

        val totalBlocks = ((totalSize + BLOCK_SIZE - 1) / BLOCK_SIZE).toInt()
        val indexTable = IntArray(totalBlocks + 1)

        csoOutput.parentFile?.mkdirs()
        RandomAccessFile(csoOutput, "rw").use { out ->
            out.setLength(0)

            // Reserve space for 24-byte header + (totalBlocks + 1) * 4 index entries
            val dataStartOffset = HEADER_SIZE.toLong() + (totalBlocks + 1L) * 4L
            out.seek(dataStartOffset)

            val rawBuf = ByteArray(BLOCK_SIZE)
            val compBuf = ByteArray(BLOCK_SIZE * 2)
            val deflater = Deflater(compressionLevel.coerceIn(1, 9), true)

            try {
                FileInputStream(isoFile).use { input ->
                    for (block in 0 until totalBlocks) {
                        val currentPos = out.filePointer.toInt()
                        var readTotal = 0
                        while (readTotal < BLOCK_SIZE) {
                            val r = input.read(rawBuf, readTotal, BLOCK_SIZE - readTotal)
                            if (r <= 0) break
                            readTotal += r
                        }
                        if (readTotal < BLOCK_SIZE) {
                            rawBuf.fill(0, readTotal, BLOCK_SIZE)
                        }

                        deflater.reset()
                        deflater.setInput(rawBuf, 0, BLOCK_SIZE)
                        deflater.finish()
                        val compressedLen = deflater.deflate(compBuf)

                        if (compressedLen > 0 && compressedLen < BLOCK_SIZE && deflater.finished()) {
                            indexTable[block] = currentPos
                            out.write(compBuf, 0, compressedLen)
                        } else {
                            // Store uncompressed block if deflate did not shrink it
                            indexTable[block] = currentPos or UNCOMPRESSED_BIT
                            out.write(rawBuf, 0, BLOCK_SIZE)
                        }

                        if (block % 256 == 0 || block == totalBlocks - 1) {
                            listener?.onProgress(
                                (block + 1).toFloat() / totalBlocks.toFloat(),
                                "Compressing block ${block + 1}/$totalBlocks..."
                            )
                        }
                    }
                }
            } finally {
                deflater.end()
            }

            indexTable[totalBlocks] = out.filePointer.toInt()

            // Write CISO header
            val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            header.put("CISO".toByteArray(Charsets.US_ASCII))
            header.putInt(HEADER_SIZE)
            header.putLong(totalSize)
            header.putInt(BLOCK_SIZE)
            header.put(1.toByte()) // version 1
            header.put(0.toByte()) // alignment = 0
            header.putShort(0)     // reserved

            out.seek(0)
            out.write(header.array())

            val idxBuf = ByteBuffer.allocate(indexTable.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (entry in indexTable) {
                idxBuf.putInt(entry)
            }
            out.write(idxBuf.array())
        }

        listener?.onProgress(1.0f, "CSO compression complete")
        return CsoResult(
            inputSizeBytes = totalSize,
            outputSizeBytes = csoOutput.length(),
            totalBlocks = totalBlocks
        )
    }

    fun decompressCsoToIso(
        csoFile: File,
        isoOutput: File,
        listener: ProgressListener? = null
    ): CsoResult {
        require(csoFile.exists() && csoFile.isFile) { "Input CSO not found: ${csoFile.absolutePath}" }

        RandomAccessFile(csoFile, "r").use { raf ->
            val hdrBytes = ByteArray(HEADER_SIZE)
            raf.readFully(hdrBytes)
            val hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = hdrBytes.copyOfRange(0, 4).decodeToString()
            require(magic == "CISO") { "Not a valid CISO (.cso) file" }

            hdr.position(8)
            val totalSize = hdr.long
            val blockSize = hdr.int
            val version = hdr.get().toInt() and 0xFF
            val align = hdr.get().toInt() and 0xFF
            require(version == 1) { "Unsupported CISO version: $version" }

            val totalBlocks = ((totalSize + blockSize - 1) / blockSize).toInt()
            val idxBytes = ByteArray((totalBlocks + 1) * 4)
            raf.readFully(idxBytes)
            val idxBuf = ByteBuffer.wrap(idxBytes).order(ByteOrder.LITTLE_ENDIAN)
            val indexTable = IntArray(totalBlocks + 1) { idxBuf.int }

            isoOutput.parentFile?.mkdirs()
            val inflater = Inflater(true)
            val outBlock = ByteArray(blockSize)

            try {
                FileOutputStream(isoOutput).use { out ->
                    var remainingTotal = totalSize
                    for (block in 0 until totalBlocks) {
                        val rawEntry = indexTable[block]
                        val isUncompressed = (rawEntry and UNCOMPRESSED_BIT) != 0
                        val readPos = (rawEntry and 0x7FFFFFFF).toLong() shl align
                        val nextPos = (indexTable[block + 1] and 0x7FFFFFFF).toLong() shl align
                        val readLen = (nextPos - readPos).toInt().coerceAtLeast(0)

                        raf.seek(readPos)
                        val chunk = ByteArray(readLen)
                        raf.readFully(chunk)

                        val bytesToWrite = minOf(remainingTotal, blockSize.toLong()).toInt()
                        if (isUncompressed) {
                            out.write(chunk, 0, minOf(bytesToWrite, chunk.size))
                        } else {
                            inflater.reset()
                            inflater.setInput(chunk)
                            val inflated = inflater.inflate(outBlock)
                            require(inflated >= bytesToWrite) {
                                "Failed to inflate CSO block #$block (got $inflated bytes, expected $bytesToWrite)"
                            }
                            out.write(outBlock, 0, bytesToWrite)
                        }

                        remainingTotal -= bytesToWrite
                        if (block % 256 == 0 || block == totalBlocks - 1) {
                            listener?.onProgress(
                                (block + 1).toFloat() / totalBlocks.toFloat(),
                                "Decompressing block ${block + 1}/$totalBlocks..."
                            )
                        }
                    }
                }
            } finally {
                inflater.end()
            }

            listener?.onProgress(1.0f, "ISO decompression complete")
            return CsoResult(
                inputSizeBytes = csoFile.length(),
                outputSizeBytes = isoOutput.length(),
                totalBlocks = totalBlocks
            )
        }
    }
}
