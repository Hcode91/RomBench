package com.rombench.core.crypto

import com.rombench.core.converter.ProgressListener
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin streaming 3DS CIA (Layer 1: AES-128-CBC Title Key) and
 * NCCH (Layer 2: AES-128-CTR) decryptor. Contains NO hardcoded retail keys;
 * all keys are supplied by the user via [CtrKeySet] (`aes_keys.txt`) and [SeedDb] (`seeddb.bin`).
 */
object NcchDecryptor {
    private const val MEDIA_UNIT_SIZE = 0x200L
    private const val CHUNK_SIZE = 256 * 1024 // 256 KB (multiple of 16)

    /**
     * Extracts and decrypts the 16-byte Title Key from a CIA Ticket section.
     * [ticketBytes] must start at the beginning of the CIA ticket (its signature type).
     */
    fun decryptTitleKeyFromTicket(ticketBytes: ByteArray, keySet: CtrKeySet): ByteArray {
        require(ticketBytes.size >= 0x140) { "CIA ticket is too small (${ticketBytes.size} bytes)" }
        val sigType = ByteBuffer.wrap(ticketBytes, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        val sigBodySize = when (sigType) {
            0x00010000, 0x00010003 -> 0x200 + 0x3C
            0x00010001, 0x00010004 -> 0x100 + 0x3C
            0x00010002, 0x00010005 -> 0x3C + 0x40
            else -> throw IllegalArgumentException("Unsupported CIA ticket signature type: 0x${sigType.toString(16)}")
        }
        val bodyStart = 4 + sigBodySize
        require(ticketBytes.size >= bodyStart + 0xB2) {
            "Truncated CIA ticket body (size=${ticketBytes.size}, need=${bodyStart + 0xB2})"
        }

        val encryptedTitleKey = ticketBytes.copyOfRange(bodyStart + 0x7F, bodyStart + 0x8F)
        val titleIdBytes = ticketBytes.copyOfRange(bodyStart + 0x9C, bodyStart + 0xA4)
        val commonKeyIndex = ticketBytes[bodyStart + 0xB1].toInt() and 0xFF

        val commonKey = keySet.getCommonKey(commonKeyIndex)
        val iv = ByteArray(16)
        System.arraycopy(titleIdBytes, 0, iv, 0, 8)

        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(commonKey, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(encryptedTitleKey)
    }

    /**
     * Streams Layer 1 (CIA Title Key AES-128-CBC) decryption of a single CIA content partition
     * from [ciaRaf] into [outFile].
     */
    fun decryptCiaPartitionToFile(
        ciaRaf: RandomAccessFile,
        offsetInCia: Long,
        size: Long,
        contentIndex: Int,
        titleKey: ByteArray,
        outFile: File,
        listener: ProgressListener? = null
    ) {
        val iv = ByteArray(16)
        iv[0] = ((contentIndex ushr 8) and 0xFF).toByte()
        iv[1] = (contentIndex and 0xFF).toByte()

        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(titleKey, "AES"), IvParameterSpec(iv))

        ciaRaf.seek(offsetInCia)
        outFile.parentFile?.mkdirs()

        val readBuf = ByteArray(CHUNK_SIZE)
        var remaining = size
        var processed = 0L

        FileOutputStream(outFile).use { out ->
            var totalBufferedMod16 = 0
            while (remaining > 0) {
                val toRead = minOf(remaining, readBuf.size.toLong()).toInt()
                val read = ciaRaf.read(readBuf, 0, toRead)
                if (read <= 0) break

                val dec = cipher.update(readBuf, 0, read)
                if (dec != null && dec.isNotEmpty()) {
                    out.write(dec)
                }
                totalBufferedMod16 = (totalBufferedMod16 + read) and 0xF
                remaining -= read
                processed += read
                listener?.onProgress(
                    (processed.toFloat() / size.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
                    "Decrypting CIA layer (partition #$contentIndex)..."
                )
            }
            if (totalBufferedMod16 == 0) {
                val finalBytes = cipher.doFinal()
                if (finalBytes != null && finalBytes.isNotEmpty()) {
                    out.write(finalBytes)
                }
            } else {
                val pad = ByteArray(16 - totalBufferedMod16)
                val finalBytes = cipher.doFinal(pad)
                if (finalBytes != null && finalBytes.size >= totalBufferedMod16) {
                    out.write(finalBytes, 0, totalBufferedMod16)
                }
            }
        }
    }

    /**
     * Decrypts an NCCH container file in-place (Layer 2: AES-128-CTR) and sets the NoCrypto flag.
     *
     * @return `true` if the NCCH was encrypted and is now decrypted; `false` if it was already decrypted.
     */
    fun decryptNcchInPlace(
        ncchFile: File,
        keySet: CtrKeySet,
        seedDb: SeedDb? = null,
        listener: ProgressListener? = null
    ): Boolean {
        RandomAccessFile(ncchFile, "rw").use { raf ->
            val fileSize = raf.length()
            require(fileSize >= 0x200) { "NCCH file too small ($fileSize bytes)" }

            val header = ByteArray(0x200)
            raf.seek(0)
            raf.readFully(header)

            val magic = header.copyOfRange(0x100, 0x104).decodeToString()
            require(magic == "NCCH") {
                "Invalid NCCH magic after CIA decryption (got '$magic'). Verify your aes_keys.txt common key."
            }

            val flags3 = header[0x18B].toInt() and 0xFF
            val flags7 = header[0x18F].toInt() and 0xFF

            // Bit 0x04 = NoCrypto (already decrypted)
            if ((flags7 and 0x04) != 0) {
                return false
            }

            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val partitionId = header.copyOfRange(0x108, 0x110)
            val ncchVersion = buf.getShort(0x112).toInt() and 0xFFFF
            val programId = buf.getLong(0x118)
            val exHeaderSize = buf.getInt(0x180).toLong() and 0xFFFFFFFFL
            val exefsOffset = (buf.getInt(0x1A0).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
            val exefsSize = (buf.getInt(0x1A4).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
            val romfsOffset = (buf.getInt(0x1B0).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE
            val romfsSize = (buf.getInt(0x1B4).toLong() and 0xFFFFFFFFL) * MEDIA_UNIT_SIZE

            val fixedCrypto = (flags7 and 0x01) != 0
            val usesSeedCrypto = (flags7 and 0x20) != 0
            val primaryKeyY = header.copyOfRange(0x00, 0x10)

            val primaryKey: ByteArray
            val secondaryKey: ByteArray

            if (fixedCrypto) {
                primaryKey = ByteArray(16)
                secondaryKey = ByteArray(16)
            } else {
                primaryKey = keySet.getNormalKey(0x2C, primaryKeyY)

                val secondarySlot = when (flags3) {
                    0x00 -> 0x2C
                    0x01 -> 0x25
                    0x0A -> 0x18
                    0x0B -> 0x1B
                    else -> throw IllegalArgumentException("Unsupported NCCH crypto method flag: 0x${flags3.toString(16)}")
                }

                val secondaryKeyY = if (usesSeedCrypto) {
                    val seed = seedDb?.getSeed(programId)
                        ?: throw IllegalStateException(
                            "Title %016X uses 9.6+ seed crypto, but no matching seed was found in seeddb.bin. Load an updated seeddb.bin first."
                                .format(programId)
                        )
                    val digest = MessageDigest.getInstance("SHA-256")
                    digest.update(primaryKeyY)
                    digest.update(seed)
                    digest.digest().copyOfRange(0, 16)
                } else {
                    primaryKeyY
                }

                secondaryKey = if (secondarySlot == 0x2C && !usesSeedCrypto) {
                    primaryKey
                } else {
                    keySet.getNormalKey(secondarySlot, secondaryKeyY)
                }
            }

            // 1. Decrypt ExHeader (0x200, length 0x800 when exHeaderSize > 0)
            if (exHeaderSize > 0 && fileSize >= 0x200) {
                listener?.onProgress(0.05f, "Decrypting NCCH ExHeader...")
                val regionLen = minOf(0x800L, fileSize - 0x200L)
                val ctr = buildNcchCounter(ncchVersion, partitionId, sectionType = 1, legacyOffset = 0x200L)
                ctrTransformInPlace(raf, 0x200L, regionLen, primaryKey, ctr)

                // Verify ExHeader SHA-256 against NCCH header[0x160..0x17F] if present
                val expectedHash = header.copyOfRange(0x160, 0x180)
                if (expectedHash.any { it != 0.toByte() } && fileSize >= 0x200L + exHeaderSize) {
                    val exHdrBytes = ByteArray(exHeaderSize.toInt())
                    raf.seek(0x200L)
                    raf.readFully(exHdrBytes)
                    val actualHash = MessageDigest.getInstance("SHA-256").digest(exHdrBytes)
                    require(actualHash.contentEquals(expectedHash)) {
                        "NCCH ExHeader SHA-256 mismatch after decryption (version=$ncchVersion, flags3=0x${flags3.toString(16)}, flags7=0x${flags7.toString(16)}). Verify slot0x2CKeyX and generatorConstant in aes_keys.txt."
                    }
                }
            }

            // 2. Decrypt ExeFS
            if (exefsSize > 0 && exefsOffset > 0 && exefsOffset < fileSize) {
                listener?.onProgress(0.15f, "Decrypting NCCH ExeFS...")
                val actualExefsSize = minOf(exefsSize, fileSize - exefsOffset)
                val baseExefsCtr = buildNcchCounter(ncchVersion, partitionId, sectionType = 2, legacyOffset = exefsOffset)

                if (primaryKey.contentEquals(secondaryKey) || actualExefsSize <= 0x200L) {
                    ctrTransformInPlace(raf, exefsOffset, actualExefsSize, primaryKey, baseExefsCtr)
                } else {
                    // ExeFS header (first 0x200 bytes) always uses primaryKey
                    ctrTransformInPlace(raf, exefsOffset, 0x200L, primaryKey, baseExefsCtr)
                    val exefsHeader = ByteArray(0x200)
                    raf.seek(exefsOffset)
                    raf.readFully(exefsHeader)

                    // Parse up to 10 ExeFS entries to know which ranges use primaryKey vs secondaryKey
                    val primaryRanges = mutableListOf<LongRange>()
                    val exefsBuf = ByteBuffer.wrap(exefsHeader).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until 10) {
                        val name = exefsHeader.copyOfRange(i * 16, i * 16 + 8)
                            .decodeToString().substringBefore('\u0000')
                        val relOffset = exefsBuf.getInt(i * 16 + 8).toLong() and 0xFFFFFFFFL
                        val entrySize = exefsBuf.getInt(i * 16 + 12).toLong() and 0xFFFFFFFFL
                        if (name.isEmpty() || entrySize == 0L) continue
                        if (name == "icon" || name == "banner") {
                            val startInExefs = 0x200L + relOffset
                            val endInExefs = minOf(actualExefsSize, startInExefs + alignMediaUnit(entrySize))
                            primaryRanges += startInExefs until endInExefs
                        }
                    }

                    // Decrypt ExeFS body in 0x200-byte media units using primaryKey for icon/banner and secondaryKey otherwise
                    var posInExefs = 0x200L
                    while (posInExefs < actualExefsSize) {
                        val usePrimary = primaryRanges.any { posInExefs in it }
                        val key = if (usePrimary) primaryKey else secondaryKey
                        // Coalesce contiguous blocks with the same key
                        var runEnd = posInExefs + MEDIA_UNIT_SIZE
                        while (runEnd < actualExefsSize) {
                            val nextPrimary = primaryRanges.any { runEnd in it }
                            if (nextPrimary != usePrimary) break
                            runEnd += MEDIA_UNIT_SIZE
                        }
                        val runLen = minOf(runEnd, actualExefsSize) - posInExefs
                        val runCtr = addCounter(baseExefsCtr, posInExefs / 16L)
                        ctrTransformInPlace(raf, exefsOffset + posInExefs, runLen, key, runCtr)
                        posInExefs += runLen
                    }
                }
            }

            // 3. Decrypt RomFS
            if (romfsSize > 0 && romfsOffset > 0 && romfsOffset < fileSize) {
                val actualRomfsSize = minOf(romfsSize, fileSize - romfsOffset)
                val romfsCtr = buildNcchCounter(ncchVersion, partitionId, sectionType = 3, legacyOffset = romfsOffset)
                ctrTransformInPlace(raf, romfsOffset, actualRomfsSize, secondaryKey, romfsCtr) { frac ->
                    listener?.onProgress(0.25f + frac * 0.70f, "Decrypting NCCH RomFS...")
                }
            }

            // 4. Update NCCH header flags to mark decrypted (NoCrypto = 0x04)
            header[0x18B] = 0 // clear crypto method
            header[0x18F] = ((flags7 and 0x21.inv()) or 0x04).toByte() // clear FixedCrypto & SeedCrypto, set NoCrypto
            raf.seek(0)
            raf.write(header)

            listener?.onProgress(1.0f, "NCCH decrypted")
            return true
        }
    }

    internal fun buildNcchCounter(
        ncchVersion: Int,
        partitionId: ByteArray,
        sectionType: Int,
        legacyOffset: Long
    ): ByteArray {
        val ctr = ByteArray(16)
        if (ncchVersion == 2 || ncchVersion == 0) {
            // 3dbrew NCCH spec: version 0 and version 2 both use reversed partitionId + sectionType
            for (i in 0 until 8) {
                ctr[i] = partitionId[7 - i]
            }
            ctr[8] = sectionType.toByte()
        } else {
            // Version 1 only: partitionId LE + big-endian byte offset at bytes 12..15
            System.arraycopy(partitionId, 0, ctr, 0, 8)
            val off = legacyOffset.toInt()
            ctr[12] = ((off ushr 24) and 0xFF).toByte()
            ctr[13] = ((off ushr 16) and 0xFF).toByte()
            ctr[14] = ((off ushr 8) and 0xFF).toByte()
            ctr[15] = (off and 0xFF).toByte()
        }
        return ctr
    }

    internal fun addCounter(baseCtr: ByteArray, blocksToAdd: Long): ByteArray {
        val result = baseCtr.copyOf()
        var carry = blocksToAdd
        var i = 15
        while (i >= 0 && carry > 0L) {
            val sum = (result[i].toInt() and 0xFF).toLong() + (carry and 0xFFL)
            result[i] = (sum and 0xFFL).toByte()
            carry = (carry ushr 8) + (sum ushr 8)
            i--
        }
        return result
    }

    private fun ctrTransformInPlace(
        raf: RandomAccessFile,
        startOffset: Long,
        length: Long,
        key: ByteArray,
        initialCounter: ByteArray,
        onFraction: ((Float) -> Unit)? = null
    ) {
        if (length <= 0L) return
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(initialCounter))

        val buf = ByteArray(CHUNK_SIZE)
        var remaining = length
        var pos = startOffset
        var done = 0L

        while (remaining > 0L) {
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            raf.seek(pos)
            raf.readFully(buf, 0, toRead)
            val transformed = cipher.update(buf, 0, toRead)
            raf.seek(pos)
            raf.write(transformed, 0, toRead)
            pos += toRead
            remaining -= toRead
            done += toRead
            onFraction?.invoke((done.toFloat() / length.toFloat()).coerceIn(0f, 1f))
        }
    }

    private fun alignMediaUnit(value: Long): Long = (value + MEDIA_UNIT_SIZE - 1L) and (MEDIA_UNIT_SIZE - 1L).inv()
}
