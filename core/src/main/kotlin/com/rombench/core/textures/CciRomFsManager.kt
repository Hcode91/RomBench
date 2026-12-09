package com.rombench.core.textures

import com.rombench.core.converter.ProgressListener
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

enum class RomFsSourceKind(val label: String) {
    RAW_ROMFS("Raw RomFS (Level 3)"),
    IVFC_ROMFS("IVFC RomFS"),
    NCCH_CXI("3DS NCCH (.cxi / .cfa)"),
    NCSD_CCI("3DS Cartridge Image (.cci / .3ds)")
}

data class RomFsLocation(
    val sourceFile: File,
    val kind: RomFsSourceKind,
    val level3Offset: Long,
    val part0Offset: Long = 0L,
    val ncchRomFsOffset: Long = 0L,
    val ncchRomFsSize: Long = 0L
)

data class IvfcBuildResult(
    val outputSizeBytes: Long,
    val hashRegionSizeBytes: Long,
    val hashRegionSha256: ByteArray
)

data class CciRepackResult(
    val outputSizeBytes: Long,
    val newRomFsSizeBytes: Long,
    val partitionCount: Int
)

/**
 * Direct 3DS `.cci` / `.3ds` / `.cxi` RomFS locator and IVFC hash-tree repacker.
 * Supports reading/extracting RomFS straight from decrypted CCI/CXI images and
 * splicing modified RomFS directories back into bootable `.cci` images with valid
 * 3-level SHA-256 IVFC hash trees and updated NCCH/NCSD headers.
 */
object CciRomFsManager {
    private const val MEDIA_UNIT_SIZE = 0x200L
    private const val IVFC_BLOCK_LOG2 = 12
    private const val IVFC_BLOCK_SIZE = 1 shl IVFC_BLOCK_LOG2 // 0x1000 (4 KB)
    private const val IVFC_HEADER_PADDED_SIZE = 0x60

    fun locateRomFs(file: File): RomFsLocation {
        require(file.exists() && file.isFile) { "File not found: ${file.absolutePath}" }
        val fileSize = file.length()

        RandomAccessFile(file, "r").use { raf ->
            // 1. Check standalone IVFC ("IVFC" at 0x0) or raw Level 3 (0x28 at 0x0)
            if (fileSize >= 0x60) {
                val head4 = ByteArray(4)
                raf.seek(0)
                raf.readFully(head4)
                if (head4.decodeToString() == "IVFC") {
                    val l3Rel = readIvfcLevel3RelativeOffset(raf, 0L)
                    return RomFsLocation(file, RomFsSourceKind.IVFC_ROMFS, l3Rel)
                }
                val firstInt = ByteBuffer.wrap(head4).order(ByteOrder.LITTLE_ENDIAN).int
                if (firstInt == 0x28) {
                    return RomFsLocation(file, RomFsSourceKind.RAW_ROMFS, 0L)
                }
            }

            // 2. Check NCSD (.cci / .3ds) or NCCH (.cxi / .cfa) at 0x100
            if (fileSize >= 0x200) {
                val magic100 = ByteArray(4)
                raf.seek(0x100)
                raf.readFully(magic100)
                when (magic100.decodeToString()) {
                    "NCSD" -> {
                        val ncsdHdr = ByteArray(0x200)
                        raf.seek(0)
                        raf.readFully(ncsdHdr)
                        val ncsdBuf = ByteBuffer.wrap(ncsdHdr).order(ByteOrder.LITTLE_ENDIAN)
                        val part0Offset = (ncsdBuf.getInt(0x120).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
                        val part0Len = (ncsdBuf.getInt(0x124).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
                        require(part0Len > 0 && part0Offset + 0x200 <= fileSize) {
                            "NCSD Partition 0 is missing or out of bounds"
                        }
                        return locateInNcch(file, raf, part0Offset, RomFsSourceKind.NCSD_CCI)
                    }
                    "NCCH" -> {
                        return locateInNcch(file, raf, 0L, RomFsSourceKind.NCCH_CXI)
                    }
                }
            }
        }

        throw IllegalArgumentException(
            "Unsupported file format for RomFS extraction. Expected a decrypted .cci, .3ds, .cxi, or .romfs file."
        )
    }

    private fun locateInNcch(
        file: File,
        raf: RandomAccessFile,
        partOffset: Long,
        kind: RomFsSourceKind
    ): RomFsLocation {
        val ncchHdr = ByteArray(0x200)
        raf.seek(partOffset)
        raf.readFully(ncchHdr)
        val magic = ncchHdr.copyOfRange(0x100, 0x104).decodeToString()
        require(magic == "NCCH") { "Partition 0 does not contain a valid NCCH header" }

        val flags7 = ncchHdr[0x18F].toInt() and 0xFF
        val isDecrypted = (flags7 and 0x04) != 0
        require(isDecrypted) {
            "This 3DS ROM is encrypted. Decrypt it first in the Convert tab before extracting RomFS."
        }

        val buf = ByteBuffer.wrap(ncchHdr).order(ByteOrder.LITTLE_ENDIAN)
        val romFsRelOffset = (buf.getInt(0x1B0).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
        val romFsSize = (buf.getInt(0x1B4).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
        require(romFsRelOffset > 0 && romFsSize > 0) {
            "This 3DS ROM does not contain a RomFS section."
        }

        val ivfcAbsOffset = partOffset + romFsRelOffset
        val ivfcMagic = ByteArray(4)
        raf.seek(ivfcAbsOffset)
        raf.readFully(ivfcMagic)
        val level3Offset = if (ivfcMagic.decodeToString() == "IVFC") {
            ivfcAbsOffset + readIvfcLevel3RelativeOffset(raf, ivfcAbsOffset)
        } else {
            ivfcAbsOffset
        }

        return RomFsLocation(
            sourceFile = file,
            kind = kind,
            level3Offset = level3Offset,
            part0Offset = partOffset,
            ncchRomFsOffset = romFsRelOffset,
            ncchRomFsSize = romFsSize
        )
    }

    private fun readIvfcLevel3RelativeOffset(raf: RandomAccessFile, ivfcOffset: Long): Long {
        val hdr = ByteArray(0x60)
        raf.seek(ivfcOffset)
        raf.readFully(hdr)
        val buf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val masterHashSize = buf.getInt(0x08).toLong() and 0xFFFFFFFFL
        val l3BlockLog2 = buf.getInt(0x4C)
        val blockSize = if (l3BlockLog2 in 9..20) (1L shl l3BlockLog2) else IVFC_BLOCK_SIZE.toLong()
        return align(IVFC_HEADER_PADDED_SIZE.toLong() + masterHashSize, blockSize)
    }

    /**
     * Builds a complete 3DS IVFC RomFS container from [sourceDir]:
     * [IVFC Header (0x60) + Master Hash + pad to 0x1000] + [Level 3] + [Level 1] + [Level 2].
     */
    fun buildIvfcRomFs(
        sourceDir: File,
        outputIvfcFile: File,
        scratchDir: File,
        listener: ProgressListener? = null
    ): IvfcBuildResult {
        scratchDir.mkdirs()
        val level3File = File(scratchDir, "romfs_level3_${System.nanoTime()}.tmp")
        try {
            listener?.onProgress(0.05f, "Building RomFS Level 3 filesystem...")
            RomFsArchive.packDirectory(sourceDir, level3File) { frac, msg ->
                listener?.onProgress(0.05f + frac * 0.40f, msg)
            }

            val level3Size = level3File.length()
            val level3PaddedSize = align(level3Size, IVFC_BLOCK_SIZE.toLong())

            // Level 2 = SHA-256 of each 0x1000 block of Level 3
            listener?.onProgress(0.50f, "Computing IVFC Level 2 SHA-256 hashes...")
            val level2Hashes = hashFileBlocks(level3File, IVFC_BLOCK_SIZE)
            val level2Size = level2Hashes.size.toLong()
            val level2Padded = padToMultiple(level2Hashes, IVFC_BLOCK_SIZE)

            // Level 1 = SHA-256 of each 0x1000 block of Level 2
            listener?.onProgress(0.65f, "Computing IVFC Level 1 SHA-256 hashes...")
            val level1Hashes = hashByteBlocks(level2Padded, IVFC_BLOCK_SIZE)
            val level1Size = level1Hashes.size.toLong()
            val level1Padded = padToMultiple(level1Hashes, IVFC_BLOCK_SIZE)

            // Master Hash = SHA-256 of each 0x1000 block of Level 1
            val masterHash = hashByteBlocks(level1Padded, IVFC_BLOCK_SIZE)
            val masterHashSize = masterHash.size

            // Build 0x60-byte IVFC header
            val ivfcHdr = ByteArray(IVFC_HEADER_PADDED_SIZE)
            val buf = ByteBuffer.wrap(ivfcHdr).order(ByteOrder.LITTLE_ENDIAN)
            "IVFC".toByteArray(Charsets.US_ASCII).copyInto(ivfcHdr, 0)
            buf.putInt(0x04, 0x00010000)
            buf.putInt(0x08, masterHashSize)

            val l1LogicalOffset = 0L
            val l2LogicalOffset = level1Padded.size.toLong()
            val l3LogicalOffset = l2LogicalOffset + level2Padded.size.toLong()

            // Level 1 descriptor
            buf.putLong(0x0C, l1LogicalOffset)
            buf.putLong(0x14, level1Size)
            buf.putInt(0x1C, IVFC_BLOCK_LOG2)
            // Level 2 descriptor
            buf.putLong(0x24, l2LogicalOffset)
            buf.putLong(0x2C, level2Size)
            buf.putInt(0x34, IVFC_BLOCK_LOG2)
            // Level 3 descriptor
            buf.putLong(0x3C, l3LogicalOffset)
            buf.putLong(0x44, level3Size)
            buf.putInt(0x4C, IVFC_BLOCK_LOG2)
            // Optional info size
            buf.putInt(0x58, 0x58)

            // Header + Master Hash padded to 0x1000 (superblock)
            val headerAndMasterSize = align(IVFC_HEADER_PADDED_SIZE.toLong() + masterHashSize.toLong(), IVFC_BLOCK_SIZE.toLong()).toInt()
            val superblock = ByteArray(headerAndMasterSize)
            System.arraycopy(ivfcHdr, 0, superblock, 0, IVFC_HEADER_PADDED_SIZE)
            System.arraycopy(masterHash, 0, superblock, IVFC_HEADER_PADDED_SIZE, masterHashSize)

            // NCCH RomFS hash region = align(0x60 + masterHashSize, 0x200)
            val hashRegionSize = align(IVFC_HEADER_PADDED_SIZE.toLong() + masterHashSize.toLong(), MEDIA_UNIT_SIZE).toInt()
            val hashRegionSha256 = MessageDigest.getInstance("SHA-256")
                .digest(superblock.copyOfRange(0, hashRegionSize))

            // Write final IVFC file: [superblock] + [Level 3 padded] + [Level 1 padded] + [Level 2 padded]
            listener?.onProgress(0.75f, "Writing IVFC RomFS container...")
            outputIvfcFile.parentFile?.mkdirs()
            FileOutputStream(outputIvfcFile).use { out ->
                out.write(superblock)

                val copyBuf = ByteArray(256 * 1024)
                FileInputStream(level3File).use { l3In ->
                    while (true) {
                        val r = l3In.read(copyBuf)
                        if (r <= 0) break
                        out.write(copyBuf, 0, r)
                    }
                }
                val l3Pad = (level3PaddedSize - level3Size).toInt()
                if (l3Pad > 0) out.write(ByteArray(l3Pad))

                out.write(level1Padded)
                out.write(level2Padded)
            }

            listener?.onProgress(1.0f, "IVFC RomFS built")
            return IvfcBuildResult(
                outputSizeBytes = outputIvfcFile.length(),
                hashRegionSizeBytes = hashRegionSize.toLong(),
                hashRegionSha256 = hashRegionSha256
            )
        } finally {
            level3File.delete()
        }
    }

    /**
     * Splices a rebuilt IVFC RomFS from [modifiedRomFsDir] back into Partition 0 of [originalCci],
     * updating NCCH and NCSD headers and preserving any secondary partitions (Manual, DLP, etc.).
     */
    fun repackCciWithRomFs(
        originalCci: File,
        modifiedRomFsDir: File,
        outputCci: File,
        scratchDir: File,
        listener: ProgressListener? = null
    ): CciRepackResult {
        val loc = locateRomFs(originalCci)
        require(loc.kind == RomFsSourceKind.NCSD_CCI) {
            "Direct CCI repacking requires a .cci / .3ds source file (got ${loc.kind.label})"
        }

        scratchDir.mkdirs()
        val newIvfcFile = File(scratchDir, "repacked_ivfc_${System.nanoTime()}.tmp")
        try {
            val ivfcResult = buildIvfcRomFs(modifiedRomFsDir, newIvfcFile, scratchDir) { frac, msg ->
                listener?.onProgress(frac * 0.60f, msg)
            }

            val newRomFsPaddedSize = align(ivfcResult.outputSizeBytes, MEDIA_UNIT_SIZE)
            val newPart0Size = align(loc.ncchRomFsOffset + newRomFsPaddedSize, MEDIA_UNIT_SIZE)

            RandomAccessFile(originalCci, "r").use { inRaf ->
                val ncsdHdr = ByteArray(0x200)
                inRaf.seek(0)
                inRaf.readFully(ncsdHdr)
                val ncsdBuf = ByteBuffer.wrap(ncsdHdr).order(ByteOrder.LITTLE_ENDIAN)

                // Read all original partition ranges
                data class PartRange(val slot: Int, val offset: Long, val size: Long)
                val otherPartitions = mutableListOf<PartRange>()
                for (slot in 1 until 8) {
                    val off = (ncsdBuf.getInt(0x120 + slot * 8).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
                    val len = (ncsdBuf.getInt(0x120 + slot * 8 + 4).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
                    if (len > 0) {
                        otherPartitions += PartRange(slot, off, len)
                    }
                }

                // Read and update Partition 0 NCCH header
                val part0NcchHdr = ByteArray(0x200)
                inRaf.seek(loc.part0Offset)
                inRaf.readFully(part0NcchHdr)
                val ncchBuf = ByteBuffer.wrap(part0NcchHdr).order(ByteOrder.LITTLE_ENDIAN)
                ncchBuf.putInt(0x104, (newPart0Size / MEDIA_UNIT_SIZE).toInt())
                ncchBuf.putInt(0x1B4, (newRomFsPaddedSize / MEDIA_UNIT_SIZE).toInt())
                ncchBuf.putInt(0x1B8, (ivfcResult.hashRegionSizeBytes / MEDIA_UNIT_SIZE).toInt())
                System.arraycopy(ivfcResult.hashRegionSha256, 0, part0NcchHdr, 0x1E0, 0x20)

                // Compute updated NCSD partition table
                var nextMediaUnit = (loc.part0Offset / MEDIA_UNIT_SIZE).toInt()
                ncsdBuf.putInt(0x120, nextMediaUnit)
                ncsdBuf.putInt(0x124, (newPart0Size / MEDIA_UNIT_SIZE).toInt())
                nextMediaUnit += (newPart0Size / MEDIA_UNIT_SIZE).toInt()

                for (p in otherPartitions) {
                    val units = (align(p.size, MEDIA_UNIT_SIZE) / MEDIA_UNIT_SIZE).toInt()
                    ncsdBuf.putInt(0x120 + p.slot * 8, nextMediaUnit)
                    ncsdBuf.putInt(0x120 + p.slot * 8 + 4, units)
                    nextMediaUnit += units
                }
                ncsdBuf.putInt(0x104, nextMediaUnit)

                // Copy original preamble (0 .. part0Offset), update NCSD header + Card Info Header
                val preamble = ByteArray(loc.part0Offset.toInt())
                inRaf.seek(0)
                inRaf.readFully(preamble)
                System.arraycopy(ncsdHdr, 0, preamble, 0, 0x200)
                val preambleBuf = ByteBuffer.wrap(preamble).order(ByteOrder.LITTLE_ENDIAN)
                if (preamble.size >= 0x1200) {
                    preambleBuf.putInt(0x300, (nextMediaUnit.toLong() * MEDIA_UNIT_SIZE).toInt())
                    System.arraycopy(part0NcchHdr, 0x100, preamble, 0x1100, 0x100)
                }

                // Stream output CCI
                outputCci.parentFile?.mkdirs()
                val copyBuf = ByteArray(256 * 1024)
                FileOutputStream(outputCci).use { out ->
                    listener?.onProgress(0.65f, "Writing NCSD header and Partition 0...")
                    out.write(preamble)
                    out.write(part0NcchHdr)

                    // Copy Partition 0 content between NCCH header (0x200) and ncchRomFsOffset
                    copyRange(inRaf, loc.part0Offset + 0x200L, loc.ncchRomFsOffset - 0x200L, out, copyBuf)

                    // Write new IVFC RomFS
                    listener?.onProgress(0.75f, "Writing repacked IVFC RomFS into Partition 0...")
                    FileInputStream(newIvfcFile).use { ivfcIn ->
                        while (true) {
                            val r = ivfcIn.read(copyBuf)
                            if (r <= 0) break
                            out.write(copyBuf, 0, r)
                        }
                    }
                    val romFsPad = (newRomFsPaddedSize - ivfcResult.outputSizeBytes).toInt()
                    if (romFsPad > 0) out.write(ByteArray(romFsPad))

                    // Copy remaining NCSD partitions (Manual, Download Play, etc.)
                    otherPartitions.forEachIndexed { idx, part ->
                        listener?.onProgress(
                            0.85f + (idx.toFloat() / otherPartitions.size.coerceAtLeast(1)) * 0.14f,
                            "Copying secondary partition #${part.slot}..."
                        )
                        copyRange(inRaf, part.offset, part.size, out, copyBuf)
                        val pad = (align(part.size, MEDIA_UNIT_SIZE) - part.size).toInt()
                        if (pad > 0) out.write(ByteArray(pad))
                    }
                }

                listener?.onProgress(1.0f, "Repacked .cci ready")
                return CciRepackResult(
                    outputSizeBytes = outputCci.length(),
                    newRomFsSizeBytes = newRomFsPaddedSize,
                    partitionCount = 1 + otherPartitions.size
                )
            }
        } finally {
            newIvfcFile.delete()
        }
    }

    private fun copyRange(
        raf: RandomAccessFile,
        startOffset: Long,
        length: Long,
        out: FileOutputStream,
        buf: ByteArray
    ) {
        if (length <= 0L) return
        raf.seek(startOffset)
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            val r = raf.read(buf, 0, toRead)
            if (r <= 0) break
            out.write(buf, 0, r)
            remaining -= r
        }
    }

    private fun hashFileBlocks(file: File, blockSize: Int): ByteArray {
        val totalLen = file.length()
        val blockCount = ((totalLen + blockSize - 1L) / blockSize).coerceAtLeast(1L).toInt()
        val hashes = ByteArray(blockCount * 32)
        val blockBuf = ByteArray(blockSize)
        val md = MessageDigest.getInstance("SHA-256")

        FileInputStream(file).use { input ->
            for (b in 0 until blockCount) {
                var filled = 0
                while (filled < blockSize) {
                    val r = input.read(blockBuf, filled, blockSize - filled)
                    if (r <= 0) break
                    filled += r
                }
                if (filled < blockSize) {
                    blockBuf.fill(0, filled, blockSize)
                }
                md.reset()
                val digest = md.digest(blockBuf)
                System.arraycopy(digest, 0, hashes, b * 32, 32)
            }
        }
        return hashes
    }

    private fun hashByteBlocks(data: ByteArray, blockSize: Int): ByteArray {
        val blockCount = ((data.size + blockSize - 1) / blockSize).coerceAtLeast(1)
        val hashes = ByteArray(blockCount * 32)
        val md = MessageDigest.getInstance("SHA-256")
        val padded = padToMultiple(data, blockSize)
        for (b in 0 until blockCount) {
            md.reset()
            md.update(padded, b * blockSize, blockSize)
            val digest = md.digest()
            System.arraycopy(digest, 0, hashes, b * 32, 32)
        }
        return hashes
    }

    private fun padToMultiple(data: ByteArray, alignment: Int): ByteArray {
        val paddedLen = if (data.isEmpty()) alignment else ((data.size + alignment - 1) / alignment) * alignment
        return if (paddedLen == data.size) data else data.copyOf(paddedLen)
    }

    private fun align(value: Long, alignment: Long): Long =
        ((value + alignment - 1L) / alignment) * alignment
}
