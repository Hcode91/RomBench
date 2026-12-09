package com.rombench.core.converter

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CiaConversionResult(
    val titleId: String,
    val partitionCount: Int,
    val outputSizeBytes: Long,
    val warnings: List<String> = emptyList()
)

data class TrimResult(
    val originalSizeBytes: Long,
    val trimmedSizeBytes: Long,
    val bytesSaved: Long
)

object CiaToCciConverter {
    private const val MEDIA_UNIT_SIZE = 0x200L
    private const val NCSD_DATA_START_OFFSET = 0x4000L // 32 media units

    private data class ContentChunk(
        val contentId: Int,
        val index: Int,
        val type: Int,
        val size: Long,
        val offsetInCia: Long
    )

    fun convert(
        ciaFile: File,
        cciOutput: File,
        allowEncrypted: Boolean = false,
        listener: ProgressListener? = null
    ): CiaConversionResult {
        require(ciaFile.exists() && ciaFile.isFile) { "Input CIA file not found: ${ciaFile.absolutePath}" }
        listener?.onProgress(0.02f, "Parsing CIA header...")

        RandomAccessFile(ciaFile, "r").use { raf ->
            val hdrBytes = ByteArray(0x20)
            raf.readFully(hdrBytes)
            val hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)

            val archiveHeaderSize = hdr.int
            require(archiveHeaderSize == 0x2020) {
                "Invalid CIA archive header size: 0x${archiveHeaderSize.toString(16)} (expected 0x2020)"
            }
            hdr.short // type
            hdr.short // version
            val certSize = hdr.int.toLong() and 0xFFFFFFFFL
            val ticketSize = hdr.int.toLong() and 0xFFFFFFFFL
            val tmdSize = hdr.int.toLong() and 0xFFFFFFFFL
            hdr.int // metaSize
            val totalContentSize = hdr.long

            val certOffset = align64(archiveHeaderSize.toLong())
            val ticketOffset = certOffset + align64(certSize)
            val tmdOffset = ticketOffset + align64(ticketSize)
            val contentStartOffset = tmdOffset + align64(tmdSize)

            // Parse TMD (Big Endian)
            listener?.onProgress(0.08f, "Reading TMD and content table...")
            raf.seek(tmdOffset)
            val sigType = raf.readInt()
            val sigBodySize = when (sigType) {
                0x00010000, 0x00010003 -> 0x200 + 0x3C
                0x00010001, 0x00010004 -> 0x100 + 0x3C
                0x00010002, 0x00010005 -> 0x3C + 0x40
                else -> throw IllegalArgumentException("Unsupported TMD signature type: 0x${sigType.toString(16)}")
            }

            val tmdHeaderStart = tmdOffset + 4L + sigBodySize
            raf.seek(tmdHeaderStart + 0x4C)
            val titleIdBigEndian = raf.readLong()
            val titleIdHex = "%016X".format(titleIdBigEndian)

            raf.seek(tmdHeaderStart + 0x9E)
            val contentCount = raf.readUnsignedShort()
            require(contentCount in 1..8) { "Unsupported CIA content partition count: $contentCount (expected 1..8)" }

            val chunkRecordsStart = tmdHeaderStart + 0xC4L + (64L * 36L)
            val chunks = mutableListOf<ContentChunk>()
            val warnings = mutableListOf<String>()
            var runningOffset = contentStartOffset

            for (i in 0 until contentCount) {
                raf.seek(chunkRecordsStart + i * 48L)
                val cId = raf.readInt()
                val cIndex = raf.readUnsignedShort()
                val cType = raf.readUnsignedShort()
                val cSize = raf.readLong()

                val isEncrypted = (cType and 0x0001) != 0
                if (isEncrypted && !allowEncrypted) {
                    throw IllegalStateException(
                        "CIA content partition #$cIndex is encrypted. Decrypt the CIA first (e.g. via GodMode9) before converting to .cci."
                    )
                } else if (isEncrypted) {
                    warnings += "Partition #$cIndex is marked encrypted; emulators may require AES keys."
                }

                chunks += ContentChunk(
                    contentId = cId,
                    index = cIndex,
                    type = cType,
                    size = cSize,
                    offsetInCia = runningOffset
                )
                runningOffset += cSize
            }

            // Compute NCSD partition layout
            val ncsdHeader = ByteArray(0x200)
            val ncsdBuf = ByteBuffer.wrap(ncsdHeader).order(ByteOrder.LITTLE_ENDIAN)

            // Magic "NCSD" at 0x100
            ncsdHeader[0x100] = 'N'.code.toByte()
            ncsdHeader[0x101] = 'C'.code.toByte()
            ncsdHeader[0x102] = 'S'.code.toByte()
            ncsdHeader[0x103] = 'D'.code.toByte()

            // Media ID (little-endian Title ID) at 0x108
            ncsdBuf.putLong(0x108, titleIdBigEndian)

            var currentMediaUnit = (NCSD_DATA_START_OFFSET / MEDIA_UNIT_SIZE).toInt()
            val partitionOffsets = LongArray(chunks.size)
            val partitionPaddedSizes = LongArray(chunks.size)

            for ((idx, chunk) in chunks.withIndex()) {
                val slot = chunk.index.coerceIn(0, 7)
                val paddedSize = alignMediaUnit(chunk.size)
                val sizeInUnits = (paddedSize / MEDIA_UNIT_SIZE).toInt()

                partitionOffsets[idx] = currentMediaUnit * MEDIA_UNIT_SIZE
                partitionPaddedSizes[idx] = paddedSize

                ncsdBuf.putInt(0x120 + slot * 8, currentMediaUnit)
                ncsdBuf.putInt(0x120 + slot * 8 + 4, sizeInUnits)
                ncsdBuf.putLong(0x190 + slot * 8, titleIdBigEndian)

                currentMediaUnit += sizeInUnits
            }

            // Total media size in media units at 0x104
            ncsdBuf.putInt(0x104, currentMediaUnit)
            // Flags: media unit size exponent = 0 (0x200 bytes)
            ncsdHeader[0x188 + 6] = 0

            // Build Card Info Header (0x200 .. 0x3FFF, zero-padded to NCSD_DATA_START_OFFSET)
            val preamble = ByteArray(NCSD_DATA_START_OFFSET.toInt())
            System.arraycopy(ncsdHeader, 0, preamble, 0, ncsdHeader.size)
            val cardInfo = ByteBuffer.wrap(preamble, 0x200, 0x1000).order(ByteOrder.LITTLE_ENDIAN)
            cardInfo.putInt(0x000, -1) // Writable address = 0xFFFFFFFF (no save on card)
            cardInfo.putInt(0x004, 0)  // Card info bitmask

            // Copy first NCCH header (0x100..0x1FF) into Card Info Header at 0x1000 if available
            val firstChunk = chunks.first()
            if (firstChunk.size >= 0x200) {
                val ncchSigAndHeader = ByteArray(0x200)
                raf.seek(firstChunk.offsetInCia)
                raf.readFully(ncchSigAndHeader)
                System.arraycopy(ncchSigAndHeader, 0x100, preamble, 0x1200, 0x100)
            }

            // Stream output file
            cciOutput.parentFile?.mkdirs()
            val totalBytesToWrite = (currentMediaUnit * MEDIA_UNIT_SIZE).coerceAtLeast(NCSD_DATA_START_OFFSET)
            var bytesWritten = 0L

            FileOutputStream(cciOutput).use { out ->
                out.write(preamble)
                bytesWritten += preamble.size

                val buffer = ByteArray(1024 * 256)
                for ((idx, chunk) in chunks.withIndex()) {
                    listener?.onProgress(
                        (bytesWritten.toFloat() / totalBytesToWrite.toFloat()).coerceIn(0.1f, 0.98f),
                        "Writing partition ${idx + 1}/${chunks.size} (slot ${chunk.index})..."
                    )
                    raf.seek(chunk.offsetInCia)
                    var remaining = chunk.size
                    while (remaining > 0) {
                        val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                        val read = raf.read(buffer, 0, toRead)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        remaining -= read
                        bytesWritten += read
                        listener?.onProgress(
                            (bytesWritten.toFloat() / totalBytesToWrite.toFloat()).coerceIn(0.1f, 0.99f),
                            "Writing partition ${idx + 1}/${chunks.size}..."
                        )
                    }
                    val padding = (partitionPaddedSizes[idx] - chunk.size).toInt()
                    if (padding > 0) {
                        out.write(ByteArray(padding))
                        bytesWritten += padding
                    }
                }
            }

            listener?.onProgress(1.0f, "Conversion complete (${chunks.size} partitions)")
            return CiaConversionResult(
                titleId = titleIdHex,
                partitionCount = chunks.size,
                outputSizeBytes = cciOutput.length(),
                warnings = warnings
            )
        }
    }

    fun trimCci(
        cciInput: File,
        cciOutput: File,
        listener: ProgressListener? = null
    ): TrimResult {
        require(cciInput.exists() && cciInput.isFile) { "Input CCI file not found: ${cciInput.absolutePath}" }
        val originalSize = cciInput.length()

        RandomAccessFile(cciInput, "r").use { raf ->
            val header = ByteArray(0x200)
            raf.readFully(header)
            val magic = header.copyOfRange(0x100, 0x104).decodeToString()
            require(magic == "NCSD") { "Not a valid 3DS .cci/.3ds (NCSD) file" }

            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            var maxEndUnit = 0x20L
            for (i in 0 until 8) {
                val offset = buf.getInt(0x120 + i * 8).toLong() and 0xFFFFFFFFL
                val length = buf.getInt(0x120 + i * 8 + 4).toLong() and 0xFFFFFFFFL
                if (length > 0) {
                    maxEndUnit = maxOf(maxEndUnit, offset + length)
                }
            }

            val trimmedSize = minOf(originalSize, maxEndUnit * MEDIA_UNIT_SIZE)
            // Update NCSD media size field in the header copy
            buf.putInt(0x104, (trimmedSize / MEDIA_UNIT_SIZE).toInt())

            cciOutput.parentFile?.mkdirs()
            FileOutputStream(cciOutput).use { out ->
                out.write(header)
                var copied = header.size.toLong()
                raf.seek(copied)
                val copyBuf = ByteArray(1024 * 256)
                while (copied < trimmedSize) {
                    val toRead = minOf(trimmedSize - copied, copyBuf.size.toLong()).toInt()
                    val read = raf.read(copyBuf, 0, toRead)
                    if (read <= 0) break
                    out.write(copyBuf, 0, read)
                    copied += read
                    listener?.onProgress(
                        (copied.toFloat() / trimmedSize.toFloat()).coerceIn(0f, 0.99f),
                        "Trimming unused padding..."
                    )
                }
            }

            listener?.onProgress(1.0f, "Trimmed successfully")
            return TrimResult(
                originalSizeBytes = originalSize,
                trimmedSizeBytes = trimmedSize,
                bytesSaved = (originalSize - trimmedSize).coerceAtLeast(0L)
            )
        }
    }

    private fun align64(value: Long): Long = (value + 63L) and 63L.inv()
    private fun alignMediaUnit(value: Long): Long = (value + MEDIA_UNIT_SIZE - 1L) and (MEDIA_UNIT_SIZE - 1L).inv()
}
