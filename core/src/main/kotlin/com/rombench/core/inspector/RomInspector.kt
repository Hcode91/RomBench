package com.rombench.core.inspector

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class ConsolePlatform(val displayName: String) {
    NINTENDO_3DS("Nintendo 3DS"),
    GAMECUBE("Nintendo GameCube"),
    WII("Nintendo Wii"),
    PSP("PlayStation Portable"),
    PS1_PS2("PlayStation 1 / 2"),
    NINTENDO_SWITCH("Nintendo Switch"),
    UNKNOWN("Unknown")
}

enum class RomFormat(val label: String) {
    CIA("3DS CIA Archive"),
    CCI("3DS Cartridge Image (NCSD / .cci / .3ds)"),
    NCCH("3DS NCCH Container (.cxi / .cfa)"),
    GC_ISO("GameCube Disc Image (.iso)"),
    WII_ISO("Wii Disc Image (.iso)"),
    RVZ("Dolphin RVZ Compressed Disc"),
    WIA("Wii ISO Archive (WIA)"),
    CSO("PSP Compressed ISO (CISO)"),
    CHD("MAME Compressed Hunks of Data (CHD)"),
    ISO9660("ISO-9660 Disc Image"),
    NSP("Nintendo Switch Submission Package (PFS0)"),
    XCI("Nintendo Switch Cartridge Image (XCI)"),
    UNKNOWN("Unknown Binary")
}

data class RomInfo(
    val fileName: String,
    val fileSizeBytes: Long,
    val platform: ConsolePlatform,
    val format: RomFormat,
    val titleId: String? = null,
    val titleName: String? = null,
    val productCode: String? = null,
    val isEncrypted: Boolean? = null,
    val details: Map<String, String> = emptyMap(),
    val recommendedActions: List<String> = emptyList()
)

object RomInspector {

    fun inspect(file: File): RomInfo {
        require(file.exists() && file.isFile) { "File does not exist: ${file.absolutePath}" }
        val size = file.length()
        val ext = file.extension.lowercase()

        RandomAccessFile(file, "r").use { raf ->
            // 1. Check CHD ("MComprHD")
            if (size >= 16) {
                val head8 = readBytes(raf, 0, 8)
                if (head8.decodeToString() == "MComprHD") {
                    return inspectChd(file, size, raf)
                }
                if (head8.copyOfRange(0, 4).decodeToString() == "CISO") {
                    return inspectCso(file, size, raf)
                }
                if (head8.copyOfRange(0, 4).decodeToString() == "PFS0") {
                    return inspectNsp(file, size, raf)
                }
                if (head8.copyOfRange(0, 4).contentEquals(byteArrayOf('R'.code.toByte(), 'V'.code.toByte(), 'Z'.code.toByte(), 0x01))) {
                    return inspectRvz(file, size, raf, isRvz = true)
                }
                if (head8.copyOfRange(0, 4).contentEquals(byteArrayOf('W'.code.toByte(), 'I'.code.toByte(), 'A'.code.toByte(), 0x01))) {
                    return inspectRvz(file, size, raf, isRvz = false)
                }
            }

            // 2. Check 3DS NCSD / NCCH / Switch XCI at offset 0x100
            if (size >= 0x200) {
                val magic100 = readBytes(raf, 0x100, 4).decodeToString()
                when (magic100) {
                    "NCSD" -> return inspectNcsd(file, size, raf)
                    "NCCH" -> return inspectNcch(file, size, raf)
                    "HEAD" -> return inspectXci(file, size, raf)
                }
            }

            // 3. Check 3DS CIA (header size == 0x2020 at offset 0)
            if (size >= 0x2040) {
                val le = ByteBuffer.wrap(readBytes(raf, 0, 0x20)).order(ByteOrder.LITTLE_ENDIAN)
                val archiveHeaderSize = le.int
                val type = le.short.toInt() and 0xFFFF
                val version = le.short.toInt() and 0xFFFF
                if (archiveHeaderSize == 0x2020 && type == 0 && version == 0) {
                    return inspectCia(file, size, raf)
                }
            }

            // 4. Check GameCube / Wii ISO magic
            if (size >= 0x60) {
                val wiiMagic = ByteBuffer.wrap(readBytes(raf, 0x18, 4)).order(ByteOrder.BIG_ENDIAN).int
                val gcMagic = ByteBuffer.wrap(readBytes(raf, 0x1C, 4)).order(ByteOrder.BIG_ENDIAN).int
                if (wiiMagic == 0x5D1C9EA3 || gcMagic == 0xC2339F3D.toInt()) {
                    return inspectGcWiiIso(file, size, raf, isWii = (wiiMagic == 0x5D1C9EA3))
                }
            }

            // 5. Check ISO-9660 Primary Volume Descriptor at sector 16 (0x8000)
            if (size >= 0x8060) {
                val pvdMagic = readBytes(raf, 0x8001, 5).decodeToString()
                if (pvdMagic == "CD001") {
                    return inspectIso9660(file, size, raf, ext)
                }
            }
        }

        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.UNKNOWN,
            format = RomFormat.UNKNOWN,
            details = mapOf("Extension" to ".$ext")
        )
    }

    private fun inspectCia(file: File, size: Long, raf: RandomAccessFile): RomInfo {
        val header = ByteBuffer.wrap(readBytes(raf, 0, 0x20)).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = header.int
        header.short // type
        header.short // version
        val certSize = header.int.toLong() and 0xFFFFFFFFL
        val tikSize = header.int.toLong() and 0xFFFFFFFFL
        val tmdSize = header.int.toLong() and 0xFFFFFFFFL
        val metaSize = header.int.toLong() and 0xFFFFFFFFL
        val contentSize = header.long

        val tmdOffset = align64(headerSize.toLong()) + align64(certSize) + align64(tikSize)
        var titleId: String? = null
        var contentCount = 0
        var encryptedFlag: Boolean? = null

        if (tmdSize >= 0x208 && tmdOffset + 0x208 <= size) {
            val sigType = ByteBuffer.wrap(readBytes(raf, tmdOffset, 4)).order(ByteOrder.BIG_ENDIAN).int
            val sigBodySize = when (sigType) {
                0x00010000, 0x00010003 -> 0x200 + 0x3C
                0x00010001, 0x00010004 -> 0x100 + 0x3C
                0x00010002, 0x00010005 -> 0x3C + 0x40
                else -> 0x100 + 0x3C
            }
            val tmdHeaderStart = tmdOffset + 4 + sigBodySize
            if (tmdHeaderStart + 0xC4 <= size) {
                val tidBytes = readBytes(raf, tmdHeaderStart + 0x4C, 8)
                titleId = tidBytes.joinToString("") { "%02X".format(it) }
                contentCount = ByteBuffer.wrap(readBytes(raf, tmdHeaderStart + 0x9E, 2))
                    .order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xFFFF

                val firstChunkOffset = tmdHeaderStart + 0xC4 + (64 * 36)
                if (firstChunkOffset + 8 <= size) {
                    val cType = ByteBuffer.wrap(readBytes(raf, firstChunkOffset + 6, 2))
                        .order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xFFFF
                    encryptedFlag = (cType and 0x0001) != 0
                }
            }
        }

        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.NINTENDO_3DS,
            format = RomFormat.CIA,
            titleId = titleId,
            isEncrypted = encryptedFlag,
            details = mapOf(
                "Content Size" to formatBytes(contentSize),
                "Content Partitions" to contentCount.toString(),
                "TMD Size" to "$tmdSize bytes",
                "Meta Size" to "$metaSize bytes"
            ),
            recommendedActions = listOf("Convert .cia to .cci", "Inspect RomFS / Textures")
        )
    }

    private fun inspectNcsd(file: File, size: Long, raf: RandomAccessFile): RomInfo {
        val header = ByteBuffer.wrap(readBytes(raf, 0x100, 0x100)).order(ByteOrder.LITTLE_ENDIAN)
        header.position(4)
        val mediaUnits = header.int.toLong() and 0xFFFFFFFFL
        val mediaId = header.long
        val titleId = "%016X".format(mediaId)

        var activePartitions = 0
        var firstPartitionOffset = 0L
        for (i in 0 until 8) {
            val partOffset = header.getInt(0x20 + i * 8).toLong() and 0xFFFFFFFFL
            val partLen = header.getInt(0x20 + i * 8 + 4).toLong() and 0xFFFFFFFFL
            if (partLen > 0) {
                activePartitions++
                if (i == 0) firstPartitionOffset = partOffset * 0x200L
            }
        }

        var productCode: String? = null
        var isEncrypted: Boolean? = null
        if (firstPartitionOffset > 0 && firstPartitionOffset + 0x200 <= size) {
            val ncchMagic = readBytes(raf, firstPartitionOffset + 0x100, 4).decodeToString()
            if (ncchMagic == "NCCH") {
                productCode = readBytes(raf, firstPartitionOffset + 0x150, 16)
                    .decodeToString().trim('\u0000', ' ')
                val flags7 = readBytes(raf, firstPartitionOffset + 0x18F, 1)[0].toInt() and 0xFF
                isEncrypted = (flags7 and 0x04) == 0
            }
        }

        val usedBytes = mediaUnits * 0x200L
        val trimmable = (size - usedBytes).coerceAtLeast(0L)

        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.NINTENDO_3DS,
            format = RomFormat.CCI,
            titleId = titleId,
            productCode = productCode,
            isEncrypted = isEncrypted,
            details = mapOf(
                "Partitions" to activePartitions.toString(),
                "Used Media Size" to formatBytes(usedBytes),
                "Trimmable Padding" to formatBytes(trimmable)
            ),
            recommendedActions = buildList {
                if (trimmable > 0) add("Trim .cci Padding")
                add("Extract RomFS / Textures")
                add("Manage LayeredFS Mods")
            }
        )
    }

    private fun inspectNcch(file: File, size: Long, raf: RandomAccessFile): RomInfo {
        val header = ByteBuffer.wrap(readBytes(raf, 0x100, 0x100)).order(ByteOrder.LITTLE_ENDIAN)
        val programId = header.getLong(0x18)
        val productCode = readBytes(raf, 0x150, 16).decodeToString().trim('\u0000', ' ')
        val flags7 = readBytes(raf, 0x18F, 1)[0].toInt() and 0xFF
        val isEncrypted = (flags7 and 0x04) == 0
        val romFsOffset = (header.getInt(0xB0).toLong() and 0xFFFFFFFFL) * 0x200L
        val romFsSize = (header.getInt(0xB4).toLong() and 0xFFFFFFFFL) * 0x200L

        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.NINTENDO_3DS,
            format = RomFormat.NCCH,
            titleId = "%016X".format(programId),
            productCode = productCode,
            isEncrypted = isEncrypted,
            details = mapOf(
                "RomFS Offset" to "0x${romFsOffset.toString(16)}",
                "RomFS Size" to formatBytes(romFsSize)
            ),
            recommendedActions = listOf("Extract RomFS / Textures")
        )
    }

    private fun inspectGcWiiIso(file: File, size: Long, raf: RandomAccessFile, isWii: Boolean): RomInfo {
        val gameId = readBytes(raf, 0, 6).decodeToString().trim('\u0000')
        val title = readBytes(raf, 0x20, 64).decodeToString().substringBefore('\u0000').trim()
        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = if (isWii) ConsolePlatform.WII else ConsolePlatform.GAMECUBE,
            format = if (isWii) RomFormat.WII_ISO else RomFormat.GC_ISO,
            titleId = gameId,
            titleName = title,
            details = mapOf(
                "Disc Header" to if (isWii) "Wii (0x5D1C9EA3)" else "GameCube (0xC2339F3D)"
            ),
            recommendedActions = listOf("Apply IPS/BPS Patch", "Manage Dolphin Texture Pack")
        )
    }

    private fun inspectRvz(file: File, size: Long, raf: RandomAccessFile, isRvz: Boolean): RomInfo {
        val version = ByteBuffer.wrap(readBytes(raf, 4, 4)).order(ByteOrder.BIG_ENDIAN).int
        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.GAMECUBE,
            format = if (isRvz) RomFormat.RVZ else RomFormat.WIA,
            details = mapOf(
                "Format Version" to "0x${version.toString(16)}",
                "Compression" to if (isRvz) "RVZ (Dolphin)" else "WIA"
            ),
            recommendedActions = listOf("Manage Dolphin Texture Pack")
        )
    }

    private fun inspectCso(file: File, size: Long, raf: RandomAccessFile): RomInfo {
        val buf = ByteBuffer.wrap(readBytes(raf, 0, 24)).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(8)
        val uncompressedSize = buf.long
        val blockSize = buf.int
        val version = buf.get().toInt() and 0xFF
        val align = buf.get().toInt() and 0xFF
        val ratio = if (uncompressedSize > 0) (size * 100.0 / uncompressedSize) else 100.0

        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.PSP,
            format = RomFormat.CSO,
            details = mapOf(
                "Uncompressed Size" to formatBytes(uncompressedSize),
                "Compression Ratio" to "%.1f%%".format(ratio),
                "Block Size" to "$blockSize bytes",
                "CISO Version" to "$version (align=$align)"
            ),
            recommendedActions = listOf("Decompress .cso to .iso", "Manage PPSSPP Texture Pack")
        )
    }

    private fun inspectChd(file: File, size: Long, raf: RandomAccessFile): RomInfo {
        val buf = ByteBuffer.wrap(readBytes(raf, 0, 16)).order(ByteOrder.BIG_ENDIAN)
        buf.position(8)
        val headerLen = buf.int
        val version = buf.int
        val details = mutableMapOf(
            "CHD Version" to "v$version",
            "Header Length" to "$headerLen bytes"
        )
        if (version == 5 && size >= 64) {
            val v5 = ByteBuffer.wrap(readBytes(raf, 16, 48)).order(ByteOrder.BIG_ENDIAN)
            val codecs = (0 until 4).map {
                val c = ByteArray(4)
                v5.get(c)
                c.decodeToString().trim('\u0000')
            }.filter { it.isNotEmpty() }
            val logicalBytes = v5.long
            val mapOffset = v5.long
            val metaOffset = v5.long
            val hunkBytes = v5.int
            details["Logical Size"] = formatBytes(logicalBytes)
            details["Hunk Size"] = "$hunkBytes bytes"
            details["Codecs"] = codecs.joinToString(", ").ifEmpty { "None (Uncompressed)" }
            details["Metadata Offset"] = "0x${metaOffset.toString(16)}"
            details["Map Offset"] = "0x${mapOffset.toString(16)}"
        }

        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.PS1_PS2,
            format = RomFormat.CHD,
            details = details,
            recommendedActions = listOf("Manage DuckStation/PCSX2 Texture Pack")
        )
    }

    private fun inspectIso9660(file: File, size: Long, raf: RandomAccessFile, ext: String): RomInfo {
        val volumeId = readBytes(raf, 0x8028, 32).decodeToString().trim('\u0000', ' ')
        val isPsp = volumeId.contains("PSP", ignoreCase = true) ||
            readBytes(raf, 0x8008, 32).decodeToString().contains("PSP", ignoreCase = true)

        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = if (isPsp) ConsolePlatform.PSP else ConsolePlatform.PS1_PS2,
            format = RomFormat.ISO9660,
            titleName = volumeId.ifEmpty { null },
            details = mapOf(
                "Volume ID" to volumeId.ifEmpty { "(none)" },
                "Extension" to ".$ext"
            ),
            recommendedActions = buildList {
                if (isPsp) add("Compress .iso to .cso")
                add("Apply IPS/BPS Patch")
            }
        )
    }

    private fun inspectNsp(file: File, size: Long, raf: RandomAccessFile): RomInfo {
        val header = ByteBuffer.wrap(readBytes(raf, 0, 16)).order(ByteOrder.LITTLE_ENDIAN)
        header.position(4)
        val fileCount = header.int
        val stringTableSize = header.int

        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.NINTENDO_SWITCH,
            format = RomFormat.NSP,
            details = mapOf(
                "Container" to "PFS0",
                "Embedded Files" to fileCount.toString(),
                "String Table" to "$stringTableSize bytes"
            ),
            recommendedActions = listOf("Manage Switch LayeredFS Mods")
        )
    }

    private fun inspectXci(file: File, size: Long, raf: RandomAccessFile): RomInfo {
        val cardSizeCode = readBytes(raf, 0x10D, 1)[0].toInt() and 0xFF
        val cardSizeLabel = when (cardSizeCode) {
            0xFA -> "1 GB"
            0xF8 -> "2 GB"
            0xF0 -> "4 GB"
            0xE0 -> "8 GB"
            0xE1 -> "16 GB"
            0xE2 -> "32 GB"
            else -> "Code 0x${cardSizeCode.toString(16)}"
        }
        return RomInfo(
            fileName = file.name,
            fileSizeBytes = size,
            platform = ConsolePlatform.NINTENDO_SWITCH,
            format = RomFormat.XCI,
            details = mapOf(
                "Cartridge Capacity" to cardSizeLabel
            ),
            recommendedActions = listOf("Manage Switch LayeredFS Mods")
        )
    }

    private fun readBytes(raf: RandomAccessFile, offset: Long, length: Int): ByteArray {
        val buf = ByteArray(length)
        raf.seek(offset)
        raf.readFully(buf)
        return buf
    }

    private fun align64(value: Long): Long = (value + 63L) and 63L.inv()

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return "%.1f KB".format(kb)
        val mb = kb / 1024.0
        if (mb < 1024) return "%.2f MB".format(mb)
        return "%.2f GB".format(mb / 1024.0)
    }
}
