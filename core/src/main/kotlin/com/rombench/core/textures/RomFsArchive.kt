package com.rombench.core.textures

import com.rombench.core.converter.ProgressListener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

data class RomFsEntry(
    val path: String,
    val dataOffset: Long,
    val dataSize: Long
)

/**
 * Pure-Kotlin reader, extractor, and builder for Nintendo 3DS RomFS (IVFC Level 3) archives.
 */
object RomFsArchive {
    private const val HEADER_SIZE = 0x28
    private const val INVALID_OFFSET = -1

    fun listEntries(romFsFile: File, baseOffset: Long = 0L): List<RomFsEntry> {
        require(romFsFile.exists() && romFsFile.isFile) { "RomFS file not found: ${romFsFile.absolutePath}" }
        val entries = mutableListOf<RomFsEntry>()

        RandomAccessFile(romFsFile, "r").use { raf ->
            val hdrBytes = ByteArray(HEADER_SIZE)
            raf.seek(baseOffset)
            raf.readFully(hdrBytes)
            val hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)

            val headerLen = hdr.int
            require(headerLen == HEADER_SIZE) { "Invalid RomFS header length: 0x${headerLen.toString(16)}" }

            hdr.int // dirHashOffset
            hdr.int // dirHashLen
            val dirMetaOffset = hdr.int
            val dirMetaLen = hdr.int
            hdr.int // fileHashOffset
            hdr.int // fileHashLen
            val fileMetaOffset = hdr.int
            val fileMetaLen = hdr.int
            val fileDataOffset = hdr.int.toLong() and 0xFFFFFFFFL

            val dirMeta = ByteArray(dirMetaLen)
            raf.seek(baseOffset + dirMetaOffset)
            raf.readFully(dirMeta)

            val fileMeta = ByteArray(fileMetaLen)
            raf.seek(baseOffset + fileMetaOffset)
            raf.readFully(fileMeta)

            val dirBuf = ByteBuffer.wrap(dirMeta).order(ByteOrder.LITTLE_ENDIAN)
            val fileBuf = ByteBuffer.wrap(fileMeta).order(ByteOrder.LITTLE_ENDIAN)

            fun walkDir(offset: Int, currentPath: String) {
                val firstChildDir = dirBuf.getInt(offset + 8)
                val firstChildFile = dirBuf.getInt(offset + 12)

                var fOff = firstChildFile
                while (fOff != INVALID_OFFSET && fOff >= 0 && fOff + 32 <= fileMeta.size) {
                    val sibling = fileBuf.getInt(fOff + 4)
                    val dataOff = fileBuf.getLong(fOff + 8)
                    val dataSize = fileBuf.getLong(fOff + 16)
                    val nameLen = fileBuf.getInt(fOff + 28)
                    val nameBytes = fileMeta.copyOfRange(fOff + 32, fOff + 32 + nameLen)
                    val name = String(nameBytes, StandardCharsets.UTF_16LE)
                    val fullPath = if (currentPath.isEmpty()) name else "$currentPath/$name"
                    entries += RomFsEntry(
                        path = fullPath,
                        dataOffset = baseOffset + fileDataOffset + dataOff,
                        dataSize = dataSize
                    )
                    fOff = sibling
                }

                var dOff = firstChildDir
                while (dOff != INVALID_OFFSET && dOff >= 0 && dOff + 24 <= dirMeta.size) {
                    val sibling = dirBuf.getInt(dOff + 4)
                    val nameLen = dirBuf.getInt(dOff + 20)
                    val nameBytes = dirMeta.copyOfRange(dOff + 24, dOff + 24 + nameLen)
                    val name = String(nameBytes, StandardCharsets.UTF_16LE)
                    val childPath = if (currentPath.isEmpty()) name else "$currentPath/$name"
                    walkDir(dOff, childPath)
                    dOff = sibling
                }
            }

            walkDir(0, "")
        }

        return entries
    }

    fun extractAll(
        romFsFile: File,
        outputDir: File,
        baseOffset: Long = 0L,
        listener: ProgressListener? = null
    ): Int {
        val entries = listEntries(romFsFile, baseOffset)
        outputDir.mkdirs()

        RandomAccessFile(romFsFile, "r").use { raf ->
            val buf = ByteArray(1024 * 128)
            entries.forEachIndexed { idx, entry ->
                val outFile = File(outputDir, entry.path)
                outFile.parentFile?.mkdirs()
                raf.seek(entry.dataOffset)
                FileOutputStream(outFile).use { out ->
                    var remaining = entry.dataSize
                    while (remaining > 0) {
                        val toRead = minOf(remaining, buf.size.toLong()).toInt()
                        val read = raf.read(buf, 0, toRead)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        remaining -= read
                    }
                }
                listener?.onProgress(
                    (idx + 1).toFloat() / entries.size.coerceAtLeast(1).toFloat(),
                    "Extracting ${entry.path}"
                )
            }
        }
        return entries.size
    }

    private class DirNode(val name: String, val parent: DirNode?) {
        val subDirs = mutableListOf<DirNode>()
        val files = mutableListOf<FileNode>()
        var metaOffset: Int = 0
        var siblingOffset: Int = INVALID_OFFSET
        var firstChildDirOffset: Int = INVALID_OFFSET
        var firstChildFileOffset: Int = INVALID_OFFSET
        var hashNextOffset: Int = INVALID_OFFSET
    }

    private class FileNode(val name: String, val file: File, val parent: DirNode) {
        var metaOffset: Int = 0
        var siblingOffset: Int = INVALID_OFFSET
        var dataOffset: Long = 0L
        var dataSize: Long = file.length()
        var hashNextOffset: Int = INVALID_OFFSET
    }

    /**
     * Packs a directory tree into a valid Nintendo 3DS RomFS archive.
     */
    fun packDirectory(
        sourceDir: File,
        outputRomFs: File,
        listener: ProgressListener? = null
    ): Int {
        require(sourceDir.exists() && sourceDir.isDirectory) {
            "Source directory not found: ${sourceDir.absolutePath}"
        }

        val root = DirNode("", null)
        val allDirs = mutableListOf<DirNode>()
        val allFiles = mutableListOf<FileNode>()

        fun scan(dir: File, node: DirNode) {
            allDirs += node
            val children = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
            for (child in children) {
                if (child.isDirectory) {
                    val sub = DirNode(child.name, node)
                    node.subDirs += sub
                    scan(child, sub)
                } else if (child.isFile) {
                    val fNode = FileNode(child.name, child, node)
                    node.files += fNode
                    allFiles += fNode
                }
            }
        }
        scan(sourceDir, root)

        // Compute metadata offsets
        var dirCursor = 0
        for (d in allDirs) {
            d.metaOffset = dirCursor
            val nameBytesLen = d.name.toByteArray(StandardCharsets.UTF_16LE).size
            dirCursor += 24 + align4(nameBytesLen)
        }
        val dirMetaSize = dirCursor

        var fileCursor = 0
        var dataCursor = 0L
        for (f in allFiles) {
            f.metaOffset = fileCursor
            f.dataOffset = dataCursor
            dataCursor = align16(dataCursor + f.dataSize)
            val nameBytesLen = f.name.toByteArray(StandardCharsets.UTF_16LE).size
            fileCursor += 32 + align4(nameBytesLen)
        }
        val fileMetaSize = fileCursor

        // Link siblings & children
        for (d in allDirs) {
            if (d.subDirs.isNotEmpty()) {
                d.firstChildDirOffset = d.subDirs.first().metaOffset
                for (i in 0 until d.subDirs.size - 1) {
                    d.subDirs[i].siblingOffset = d.subDirs[i + 1].metaOffset
                }
            }
            if (d.files.isNotEmpty()) {
                d.firstChildFileOffset = d.files.first().metaOffset
                for (i in 0 until d.files.size - 1) {
                    d.files[i].siblingOffset = d.files[i + 1].metaOffset
                }
            }
        }

        // Hash tables
        val dirHashCount = hashTableSize(allDirs.size)
        val fileHashCount = hashTableSize(allFiles.size)
        val dirHashTable = IntArray(dirHashCount) { INVALID_OFFSET }
        val fileHashTable = IntArray(fileHashCount) { INVALID_OFFSET }

        for (d in allDirs) {
            val parentOff = d.parent?.metaOffset ?: 0
            val bucket = (romFsHash(parentOff, d.name) % dirHashCount.toUInt()).toInt()
            d.hashNextOffset = dirHashTable[bucket]
            dirHashTable[bucket] = d.metaOffset
        }
        for (f in allFiles) {
            val bucket = (romFsHash(f.parent.metaOffset, f.name) % fileHashCount.toUInt()).toInt()
            f.hashNextOffset = fileHashTable[bucket]
            fileHashTable[bucket] = f.metaOffset
        }

        val dirHashOffset = HEADER_SIZE
        val dirHashLen = dirHashCount * 4
        val dirMetaOffset = dirHashOffset + dirHashLen
        val fileHashOffset = dirMetaOffset + dirMetaSize
        val fileHashLen = fileHashCount * 4
        val fileMetaOffset = fileHashOffset + fileHashLen
        val fileDataOffset = align16((fileMetaOffset + fileMetaSize).toLong()).toInt()

        outputRomFs.parentFile?.mkdirs()
        FileOutputStream(outputRomFs).use { out ->
            // Header
            val hdr = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            hdr.putInt(HEADER_SIZE)
            hdr.putInt(dirHashOffset)
            hdr.putInt(dirHashLen)
            hdr.putInt(dirMetaOffset)
            hdr.putInt(dirMetaSize)
            hdr.putInt(fileHashOffset)
            hdr.putInt(fileHashLen)
            hdr.putInt(fileMetaOffset)
            hdr.putInt(fileMetaSize)
            hdr.putInt(fileDataOffset)
            out.write(hdr.array())

            // Dir hash table
            writeIntArrayLE(out, dirHashTable)

            // Dir metadata table
            val dirMetaOut = ByteArrayOutputStream(dirMetaSize)
            for (d in allDirs) {
                val nameBytes = d.name.toByteArray(StandardCharsets.UTF_16LE)
                val rec = ByteBuffer.allocate(24 + align4(nameBytes.size)).order(ByteOrder.LITTLE_ENDIAN)
                rec.putInt(d.parent?.metaOffset ?: 0)
                rec.putInt(d.siblingOffset)
                rec.putInt(d.firstChildDirOffset)
                rec.putInt(d.firstChildFileOffset)
                rec.putInt(d.hashNextOffset)
                rec.putInt(nameBytes.size)
                rec.put(nameBytes)
                dirMetaOut.write(rec.array())
            }
            out.write(dirMetaOut.toByteArray())

            // File hash table
            writeIntArrayLE(out, fileHashTable)

            // File metadata table
            val fileMetaOut = ByteArrayOutputStream(fileMetaSize)
            for (f in allFiles) {
                val nameBytes = f.name.toByteArray(StandardCharsets.UTF_16LE)
                val rec = ByteBuffer.allocate(32 + align4(nameBytes.size)).order(ByteOrder.LITTLE_ENDIAN)
                rec.putInt(f.parent.metaOffset)
                rec.putInt(f.siblingOffset)
                rec.putLong(f.dataOffset)
                rec.putLong(f.dataSize)
                rec.putInt(f.hashNextOffset)
                rec.putInt(nameBytes.size)
                rec.put(nameBytes)
                fileMetaOut.write(rec.array())
            }
            out.write(fileMetaOut.toByteArray())

            // Pad to fileDataOffset
            val preDataBytes = fileMetaOffset + fileMetaSize
            if (fileDataOffset > preDataBytes) {
                out.write(ByteArray(fileDataOffset - preDataBytes))
            }

            // Write file data blocks
            val copyBuf = ByteArray(1024 * 128)
            allFiles.forEachIndexed { idx, f ->
                f.file.inputStream().use { input ->
                    var read: Int
                    while (input.read(copyBuf).also { read = it } != -1) {
                        out.write(copyBuf, 0, read)
                    }
                }
                val padded = align16(f.dataSize)
                val padBytes = (padded - f.dataSize).toInt()
                if (padBytes > 0) out.write(ByteArray(padBytes))

                listener?.onProgress(
                    (idx + 1).toFloat() / allFiles.size.coerceAtLeast(1).toFloat(),
                    "Packing ${f.name}"
                )
            }
        }

        listener?.onProgress(1.0f, "Packed ${allFiles.size} files into RomFS")
        return allFiles.size
    }

    private fun romFsHash(parentOffset: Int, name: String): UInt {
        var hash = (parentOffset xor 123456789).toUInt()
        for (ch in name) {
            hash = (hash shr 5) or (hash shl 27)
            hash = hash xor ch.code.toUInt()
        }
        return hash
    }

    private fun hashTableSize(entryCount: Int): Int {
        if (entryCount < 3) return 3
        var count = entryCount
        if (count < 19) return count or 1
        while (count % 2 == 0 || count % 3 == 0 || count % 5 == 0 || count % 7 == 0 || count % 11 == 0 || count % 13 == 0 || count % 17 == 0) {
            count++
        }
        return count
    }

    private fun writeIntArrayLE(out: FileOutputStream, arr: IntArray) {
        val bb = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in arr) bb.putInt(v)
        out.write(bb.array())
    }

    private fun align4(v: Int): Int = (v + 3) and 3.inv()
    private fun align16(v: Long): Long = (v + 15L) and 15L.inv()
}
