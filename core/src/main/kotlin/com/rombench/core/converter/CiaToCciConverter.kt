package com.rombench.core.converter

import com.rombench.core.crypto.CtrKeySet
import com.rombench.core.crypto.NcchDecryptor
import com.rombench.core.crypto.SeedDb
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CiaConversionResult(
    val titleId: String,
    val partitionCount: Int,
    val outputSizeBytes: Long,
    val warnings: List<String> = emptyList(),
    val decryptedPartitions: Int = 0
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
    ) {
        val isCiaEncrypted: Boolean get() = (type and 0x0001) != 0
    }

    fun convert(
        ciaFile: File,
        cciOutput: File,
        allowEncrypted: Boolean = false,
        keySet: CtrKeySet? = null,
        seedDb: SeedDb? = null,
        scratchDir: File? = null,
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
            hdr.long // totalContentSize

            val certOffset = align64(archiveHeaderSize.toLong())
            val ticketOffset = certOffset + align64(certSize)
            val tmdOffset = ticketOffset + align64(ticketSize)
            val contentStartOffset = tmdOffset + align64(tmdSize)

            // Parse TMD (Big Endian)
            listener?.onProgress(0.06f, "Reading TMD and content table...")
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
                if (isEncrypted && keySet == null && !allowEncrypted) {
                    throw IllegalStateException(
                        "CIA content partition #$cIndex is encrypted. Load your aes_keys.txt (and seeddb.bin for 9.6+ seed titles) to decrypt on-device."
                    )
                } else if (isEncrypted && keySet == null) {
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

            // Decrypt CIA Title Key from Ticket if any partition has Layer 1 encryption
            val needsCiaLayer1 = chunks.any { it.isCiaEncrypted } && keySet != null
            val titleKey: ByteArray? = if (needsCiaLayer1) {
                listener?.onProgress(0.08f, "Decrypting CIA Title Key from Ticket...")
                val ticketBytes = ByteArray(ticketSize.toInt())
                raf.seek(ticketOffset)
                raf.readFully(ticketBytes)
                NcchDecryptor.decryptTitleKeyFromTicket(ticketBytes, keySet!!)
            } else {
                null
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
            val partitionPaddedSizes = LongArray(chunks.size)

            for ((idx, chunk) in chunks.withIndex()) {
                val slot = chunk.index.coerceIn(0, 7)
                val paddedSize = alignMediaUnit(chunk.size)
                val sizeInUnits = (paddedSize / MEDIA_UNIT_SIZE).toInt()

                partitionPaddedSizes[idx] = paddedSize

                ncsdBuf.putInt(0x120 + slot * 8, currentMediaUnit)
                ncsdBuf.putInt(0x120 + slot * 8 + 4, sizeInUnits)
                ncsdBuf.putLong(0x190 + slot * 8, titleIdBigEndian)

                currentMediaUnit += sizeInUnits
            }

            // Total media size in media units at 0x104
            ncsdBuf.putInt(0x104, currentMediaUnit)
            // NCSD Partition Flags (0x188..0x18F) per 3dbrew NCSD spec:
            ncsdHeader[0x188 + 3] = 1 // Media Card Device: 1 = NOR Flash
            ncsdHeader[0x188 + 4] = 1 // Media Platform Index: 1 = CTR (3DS)
            ncsdHeader[0x188 + 5] = 1 // Media Type Index: 1 = Card1
            ncsdHeader[0x188 + 6] = 0 // Media Unit Size exponent = 0 (0x200 bytes)

            // Build Card Info Header (0x200 .. 0x3FFF, zero-padded to NCSD_DATA_START_OFFSET)
            val preamble = ByteArray(NCSD_DATA_START_OFFSET.toInt())
            System.arraycopy(ncsdHeader, 0, preamble, 0, ncsdHeader.size)
            val preambleBuf = ByteBuffer.wrap(preamble).order(ByteOrder.LITTLE_ENDIAN)
            preambleBuf.putInt(0x200, -1) // 0x200: CARD1 writable address = 0xFFFFFFFF
            preambleBuf.putInt(0x204, 0)  // 0x204: Card info bitmask
            preambleBuf.putInt(0x300, (currentMediaUnit * MEDIA_UNIT_SIZE).toInt()) // 0x300: Filled size of cartridge
            preambleBuf.putLong(0x1000, titleIdBigEndian) // 0x1000: InitialData.Seed (Title ID LE)

            // Stream output file
            cciOutput.parentFile?.mkdirs()
            val workDir = (scratchDir ?: cciOutput.parentFile ?: File(System.getProperty("java.io.tmpdir")))
                .apply { mkdirs() }
            val totalBytesToWrite = (currentMediaUnit * MEDIA_UNIT_SIZE).coerceAtLeast(NCSD_DATA_START_OFFSET)
            var bytesWritten = 0L
            var decryptedCount = 0
            var firstNcchHeaderCopied = false
            var firstNcchHeaderBytes: ByteArray? = null

            FileOutputStream(cciOutput).use { out ->
                out.write(preamble)
                bytesWritten += preamble.size

                val buffer = ByteArray(1024 * 256)
                for ((idx, chunk) in chunks.withIndex()) {
                    val baseFrac = (bytesWritten.toFloat() / totalBytesToWrite.toFloat()).coerceIn(0.1f, 0.95f)

                    // Check if this partition needs Layer 1 (CIA) or Layer 2 (NCCH) decryption
                    val needsNcchCheck = if (!chunk.isCiaEncrypted && chunk.size >= 0x200) {
                        val peek = ByteArray(0x200)
                        raf.seek(chunk.offsetInCia)
                        raf.readFully(peek)
                        val isNcch = peek.copyOfRange(0x100, 0x104).decodeToString() == "NCCH"
                        val ncchEncrypted = isNcch && ((peek[0x18F].toInt() and 0x04) == 0)
                        if (ncchEncrypted && keySet == null && !allowEncrypted) {
                            throw IllegalStateException(
                                "NCCH partition #${chunk.index} is encrypted. Load your aes_keys.txt (and seeddb.bin for 9.6+ seed titles) to decrypt on-device."
                            )
                        }
                        ncchEncrypted && keySet != null
                    } else {
                        false
                    }

                    val shouldDecryptPartition = (chunk.isCiaEncrypted && titleKey != null) || needsNcchCheck

                    if (shouldDecryptPartition && keySet != null) {
                        val tempNcch = File(workDir, "ncch_part_${chunk.index}_${System.nanoTime()}.tmp")
                        try {
                            if (chunk.isCiaEncrypted && titleKey != null) {
                                NcchDecryptor.decryptCiaPartitionToFile(
                                    ciaRaf = raf,
                                    offsetInCia = chunk.offsetInCia,
                                    size = chunk.size,
                                    contentIndex = chunk.index,
                                    titleKey = titleKey,
                                    outFile = tempNcch
                                ) { frac, msg ->
                                    listener?.onProgress((baseFrac + frac * 0.25f).coerceIn(0.1f, 0.96f), msg)
                                }
                            } else {
                                raf.seek(chunk.offsetInCia)
                                FileOutputStream(tempNcch).use { tmpOut ->
                                    var rem = chunk.size
                                    while (rem > 0) {
                                        val toRead = minOf(rem, buffer.size.toLong()).toInt()
                                        val r = raf.read(buffer, 0, toRead)
                                        if (r <= 0) break
                                        tmpOut.write(buffer, 0, r)
                                        rem -= r
                                    }
                                }
                            }

                            val ncchDecrypted = NcchDecryptor.decryptNcchInPlace(
                                ncchFile = tempNcch,
                                keySet = keySet,
                                seedDb = seedDb
                            ) { frac, msg ->
                                listener?.onProgress((baseFrac + 0.25f + frac * 0.25f).coerceIn(0.1f, 0.97f), msg)
                            }
                            if (chunk.isCiaEncrypted || ncchDecrypted) {
                                decryptedCount++
                            }

                            if (!firstNcchHeaderCopied && tempNcch.length() >= 0x200) {
                                RandomAccessFile(tempNcch, "r").use { tmpRaf ->
                                    val ncchHdr = ByteArray(0x100)
                                    tmpRaf.seek(0x100)
                                    tmpRaf.readFully(ncchHdr)
                                    firstNcchHeaderBytes = ncchHdr
                                    firstNcchHeaderCopied = true
                                }
                            }

                            FileInputStream(tempNcch).use { tmpIn ->
                                while (true) {
                                    val r = tmpIn.read(buffer)
                                    if (r <= 0) break
                                    out.write(buffer, 0, r)
                                    bytesWritten += r
                                    listener?.onProgress(
                                        (bytesWritten.toFloat() / totalBytesToWrite.toFloat()).coerceIn(0.1f, 0.99f),
                                        "Writing decrypted partition ${idx + 1}/${chunks.size}..."
                                    )
                                }
                            }
                        } finally {
                            tempNcch.delete()
                        }
                    } else {
                        listener?.onProgress(
                            baseFrac,
                            "Writing partition ${idx + 1}/${chunks.size} (slot ${chunk.index})..."
                        )
                        if (!firstNcchHeaderCopied && chunk.size >= 0x200) {
                            val ncchHdr = ByteArray(0x100)
                            raf.seek(chunk.offsetInCia + 0x100)
                            raf.readFully(ncchHdr)
                            firstNcchHeaderBytes = ncchHdr
                            firstNcchHeaderCopied = true
                        }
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
                    }

                    val padding = (partitionPaddedSizes[idx] - chunk.size).toInt()
                    if (padding > 0) {
                        out.write(ByteArray(padding))
                        bytesWritten += padding
                    }
                }
            }

            // Patch first decrypted NCCH header (0x100..0x1FF) into InitialData.NcchHeader at 0x1100
            // and copy its ExHeader SHA-256 hash (NCCH+0x160..0x17F) into NCSD header at 0x160..0x17F
            firstNcchHeaderBytes?.let { hdrSlice ->
                RandomAccessFile(cciOutput, "rw").use { outRaf ->
                    outRaf.seek(0x160)
                    outRaf.write(hdrSlice, 0x60, 0x20)
                    outRaf.seek(0x1100)
                    outRaf.write(hdrSlice)
                }
            }

            listener?.onProgress(1.0f, "Conversion complete (${chunks.size} partitions)")
            return CiaConversionResult(
                titleId = titleIdHex,
                partitionCount = chunks.size,
                outputSizeBytes = cciOutput.length(),
                warnings = warnings,
                decryptedPartitions = decryptedCount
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
