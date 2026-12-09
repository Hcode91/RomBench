package com.rombench.core

import com.rombench.core.converter.BatchZipProcessor
import com.rombench.core.converter.CiaToCciConverter
import com.rombench.core.converter.CsoConverter
import com.rombench.core.crypto.CtrKeySet
import com.rombench.core.crypto.NcchDecryptor
import com.rombench.core.crypto.SeedDb
import com.rombench.core.inspector.ConsolePlatform
import com.rombench.core.inspector.RomFormat
import com.rombench.core.inspector.RomInspector
import com.rombench.core.inspector.TitleType3ds
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.rombench.core.patcher.BpsPatcher
import com.rombench.core.patcher.IpsPatcher
import com.rombench.core.patcher.LayeredFsManager
import com.rombench.core.textures.CciRomFsManager
import com.rombench.core.textures.Pica200Format
import com.rombench.core.textures.Pica200TextureCodec
import com.rombench.core.textures.RomFsArchive
import com.rombench.core.textures.RomFsSourceKind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RomBenchCoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testCiaToCciConversionAndTrimming() {
        val ciaFile = tempFolder.newFile("sample_game.cia")
        val titleId = 0x0004000000123400L

        // Build a minimal valid decrypted CIA with 1 NCCH partition (0x600 bytes)
        val ncch = ByteArray(0x600)
        ncch[0x100] = 'N'.code.toByte()
        ncch[0x101] = 'C'.code.toByte()
        ncch[0x102] = 'C'.code.toByte()
        ncch[0x103] = 'H'.code.toByte()
        "CTR-P-TEST".toByteArray().copyInto(ncch, 0x150)
        ncch[0x18F] = 0x04 // NoCrypto flag

        // Build TMD (sigType RSA-2048 SHA256 = 0x00010004 -> sigBody 0x13C)
        val tmdHeaderStart = 4 + 0x13C
        val chunkStart = tmdHeaderStart + 0xC4 + 64 * 36
        val tmd = ByteArray(chunkStart + 48)
        val tmdBuf = ByteBuffer.wrap(tmd).order(ByteOrder.BIG_ENDIAN)
        tmdBuf.putInt(0, 0x00010004)
        tmdBuf.putLong(tmdHeaderStart + 0x4C, titleId)
        tmdBuf.putShort(tmdHeaderStart + 0x9E, 1) // 1 content chunk
        // Chunk 0
        tmdBuf.putInt(chunkStart, 0)         // contentId
        tmdBuf.putShort(chunkStart + 4, 0)   // contentIndex = 0 (CXI)
        tmdBuf.putShort(chunkStart + 6, 0)   // contentType = 0 (decrypted)
        tmdBuf.putLong(chunkStart + 8, ncch.size.toLong())

        // CIA header (0x2020 bytes)
        val ciaHdr = ByteArray(0x2020)
        val hdrBuf = ByteBuffer.wrap(ciaHdr).order(ByteOrder.LITTLE_ENDIAN)
        hdrBuf.putInt(0x00, 0x2020)
        hdrBuf.putInt(0x08, 0) // certSize
        hdrBuf.putInt(0x0C, 0) // ticketSize
        hdrBuf.putInt(0x10, tmd.size)
        hdrBuf.putInt(0x14, 0) // metaSize
        hdrBuf.putLong(0x18, ncch.size.toLong())

        val out = ByteArrayOutputStream()
        out.write(ciaHdr)
        out.write(ByteArray((64 - (ciaHdr.size % 64)) % 64))
        out.write(tmd)
        out.write(ByteArray((64 - (tmd.size % 64)) % 64))
        out.write(ncch)
        ciaFile.writeBytes(out.toByteArray())

        // Inspect CIA
        val ciaInfo = RomInspector.inspect(ciaFile)
        assertEquals(ConsolePlatform.NINTENDO_3DS, ciaInfo.platform)
        assertEquals(RomFormat.CIA, ciaInfo.format)
        assertEquals("0004000000123400", ciaInfo.titleId)
        assertEquals(false, ciaInfo.isEncrypted)

        // Convert CIA -> CCI
        val cciFile = File(tempFolder.root, "sample_game.cci")
        val convResult = CiaToCciConverter.convert(ciaFile, cciFile)
        assertEquals("0004000000123400", convResult.titleId)
        assertEquals(1, convResult.partitionCount)
        assertEquals(0x4000L + 0x600L, convResult.outputSizeBytes)

        // Inspect CCI
        val cciInfo = RomInspector.inspect(cciFile)
        assertEquals(RomFormat.CCI, cciInfo.format)
        assertEquals("0004000000123400", cciInfo.titleId)
        assertEquals("CTR-P-TEST", cciInfo.productCode)
        assertEquals(false, cciInfo.isEncrypted)

        // Append 4KB of 0xFF padding and trim it
        val paddedCci = File(tempFolder.root, "padded.cci")
        paddedCci.writeBytes(cciFile.readBytes() + ByteArray(4096) { 0xFF.toByte() })
        val trimmedCci = File(tempFolder.root, "trimmed.cci")
        val trimResult = CiaToCciConverter.trimCci(paddedCci, trimmedCci)
        assertEquals(4096L, trimResult.bytesSaved)
        assertEquals(cciFile.length(), trimmedCci.length())
    }

    @Test
    fun testCsoCompressAndDecompressRoundTrip() {
        val isoFile = tempFolder.newFile("psp_game.iso")
        val isoData = ByteArray(2048 * 12) { i -> ((i / 16) % 256).toByte() }
        isoFile.writeBytes(isoData)

        val csoFile = File(tempFolder.root, "psp_game.cso")
        val comp = CsoConverter.compressIsoToCso(isoFile, csoFile, compressionLevel = 6)
        assertTrue("CSO should be smaller than repetitive ISO", comp.outputSizeBytes < comp.inputSizeBytes)

        val info = RomInspector.inspect(csoFile)
        assertEquals(ConsolePlatform.PSP, info.platform)
        assertEquals(RomFormat.CSO, info.format)

        val restoredIso = File(tempFolder.root, "restored.iso")
        CsoConverter.decompressCsoToIso(csoFile, restoredIso)
        assertArrayEquals(isoData, restoredIso.readBytes())
    }

    @Test
    fun testRomFsPackListAndExtractRoundTrip() {
        val srcDir = tempFolder.newFolder("romfs_src")
        File(srcDir, "textures/ui").mkdirs()
        File(srcDir, "textures/ui/title.bin").writeText("TITLE_TEX_DATA")
        File(srcDir, "config.txt").writeText("version=1.0")

        val romFsFile = File(tempFolder.root, "packed.romfs")
        val packedCount = RomFsArchive.packDirectory(srcDir, romFsFile)
        assertEquals(2, packedCount)

        val entries = RomFsArchive.listEntries(romFsFile)
        assertEquals(2, entries.size)
        assertTrue(entries.any { it.path == "textures/ui/title.bin" })
        assertTrue(entries.any { it.path == "config.txt" })

        val extractDir = tempFolder.newFolder("romfs_out")
        RomFsArchive.extractAll(romFsFile, extractDir)
        assertEquals("TITLE_TEX_DATA", File(extractDir, "textures/ui/title.bin").readText())
        assertEquals("version=1.0", File(extractDir, "config.txt").readText())
    }

    @Test
    fun testPica200TextureEncodeDecodeRoundTrip() {
        val w = 16
        val h = 16
        val pixels = IntArray(w * h) { i ->
            val r = (i * 3) and 0xFF
            val g = (i * 5) and 0xFF
            val b = (i * 7) and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val encodedRgba8 = Pica200TextureCodec.encodeFromArgb(pixels, w, h, Pica200Format.RGBA8)
        val decodedRgba8 = Pica200TextureCodec.decodeToArgb(encodedRgba8, w, h, Pica200Format.RGBA8)
        assertArrayEquals(pixels, decodedRgba8)

        val encodedRgb8 = Pica200TextureCodec.encodeFromArgb(pixels, w, h, Pica200Format.RGB8)
        val decodedRgb8 = Pica200TextureCodec.decodeToArgb(encodedRgb8, w, h, Pica200Format.RGB8)
        assertArrayEquals(pixels, decodedRgb8)
    }

    @Test
    fun testIpsCreateAndApplyWithTruncation() {
        val original = "Hello World! This is an original ROM image.".toByteArray()
        val modified = "Hello RomBench! Patched!".toByteArray()

        val patch = IpsPatcher.createPatch(original, modified)
        val patched = IpsPatcher.applyPatch(original, patch)
        assertArrayEquals(modified, patched)
    }

    @Test
    fun testBpsApplyWithCrcVerification() {
        val source = "ABCDEFGH".toByteArray()
        val target = "ABCD1234".toByteArray()

        // Build minimal valid BPS1 patch: SourceRead(4) + TargetRead(4, "1234")
        val body = ByteArrayOutputStream()
        body.write("BPS1".toByteArray())
        fun writeVarInt(v: Long) {
            var x = v
            while (true) {
                val b = (x and 0x7F).toInt()
                x = x ushr 7
                if (x == 0L) {
                    body.write(b or 0x80)
                    break
                }
                body.write(b)
                x--
            }
        }
        writeVarInt(source.size.toLong())
        writeVarInt(target.size.toLong())
        writeVarInt(0L) // metadata size
        // Action 0 (SourceRead), len = 4 -> ((4-1) << 2) | 0 = 12
        writeVarInt(12L)
        // Action 1 (TargetRead), len = 4 -> ((4-1) << 2) | 1 = 13
        writeVarInt(13L)
        body.write("1234".toByteArray())

        val srcCrc = BpsPatcher.crc32(source).toInt()
        val tgtCrc = BpsPatcher.crc32(target).toInt()
        val prePatch = ByteBuffer.allocate(body.size() + 8).order(ByteOrder.LITTLE_ENDIAN)
        prePatch.put(body.toByteArray())
        prePatch.putInt(srcCrc)
        prePatch.putInt(tgtCrc)
        val preBytes = prePatch.array()
        val patchCrc = BpsPatcher.crc32(preBytes).toInt()

        val fullPatch = ByteBuffer.allocate(preBytes.size + 4).order(ByteOrder.LITTLE_ENDIAN)
        fullPatch.put(preBytes)
        fullPatch.putInt(patchCrc)

        val result = BpsPatcher.applyPatch(source, fullPatch.array())
        assertArrayEquals(target, result.outputBytes)
    }

    @Test
    fun testLayeredFsModToggleAndConflictDetection() {
        val modsRoot = tempFolder.newFolder("mods")
        val titleId = "0004000000123400"
        val modA = File(modsRoot, "$titleId/HD_HUD/romfs/ui/hud.bch")
        val modB = File(modsRoot, "$titleId/Dark_UI/romfs/ui/hud.bch")
        modA.parentFile.mkdirs()
        modB.parentFile.mkdirs()
        modA.writeText("A")
        modB.writeText("B")

        val mods = LayeredFsManager.listMods(modsRoot, titleId)
        assertEquals(2, mods.size)
        val conflicts = LayeredFsManager.detectConflicts(mods)
        assertEquals(1, conflicts.size)
        assertEquals("romfs/ui/hud.bch", conflicts.first().relativePath)

        // Disable one mod -> conflict disappears
        val toggled = LayeredFsManager.toggleMod(mods.first())
        assertFalse(toggled.enabled)
        val refreshed = LayeredFsManager.listMods(modsRoot, titleId)
        assertTrue(LayeredFsManager.detectConflicts(refreshed).isEmpty())
    }

    @Test
    fun testTitleType3dsClassification() {
        assertEquals(TitleType3ds.GAME, TitleType3ds.fromTitleId("0004000000123400"))
        assertTrue(TitleType3ds.fromTitleId("0004000000123400").supportsCciOutput)
        assertEquals(TitleType3ds.UPDATE, TitleType3ds.fromTitleId("0004000E00123400"))
        assertFalse(TitleType3ds.fromTitleId("0004000E00123400").supportsCciOutput)
        assertEquals(TitleType3ds.DLC, TitleType3ds.fromTitleId("0004008C00123400"))
        assertFalse(TitleType3ds.fromTitleId("0004008C00123400").supportsCciOutput)
        assertEquals(TitleType3ds.DSIWARE, TitleType3ds.fromTitleId("000480044B455956"))
    }

    @Test
    fun testBatchZipLazyProcessing() {
        val zipFile = tempFolder.newFile("psp_pack.zip")
        val isoBytes = ByteArray(2048 * 4) { (it % 64).toByte() }
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            zos.putNextEntry(ZipEntry("game_a.iso"))
            zos.write(isoBytes)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("nested/game_b.iso"))
            zos.write(isoBytes)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("readme.txt"))
            zos.write("ignored".toByteArray())
            zos.closeEntry()
        }

        val outDir = tempFolder.newFolder("batch_out")
        val scratchDir = tempFolder.newFolder("batch_scratch")
        val result = BatchZipProcessor.processZipLazily(
            zipFile = zipFile,
            outputDir = outDir,
            scratchDir = scratchDir,
            allowedExtensions = setOf("iso"),
            groupedSubfolder = true
        ) { extracted, targetDir, _ ->
            val dst = File(targetDir, "${extracted.nameWithoutExtension}.cso")
            CsoConverter.compressIsoToCso(extracted, dst)
            dst
        }

        assertEquals(2, result.totalMatched)
        assertEquals(2, result.succeeded)
        assertEquals(0, result.failed)
        // Verify scratch dir was cleaned up after each lazy extraction
        assertTrue(scratchDir.listFiles().isNullOrEmpty())
        val groupedDir = File(outDir, "psp_pack")
        assertEquals(2, groupedDir.listFiles()?.count { it.extension == "cso" })
    }

    @Test
    fun testEncryptedCiaWithSeedCryptoDecryption() {
        // Synthetic test keys only (no real retail keys)
        val aesKeysText = """
            # Synthetic unit-test aes_keys.txt (Citra/Azahar format: common0 is slot 0x3D KeyY)
            generatorConstant=11223344556677889900AABBCCDDEEFF
            slot0x3DKeyX=D0D1D2D3D4D5D6D7D8D9DADBDCDDDEDF
            common0=0102030405060708090A0B0C0D0E0F10
            slot0x2CKeyX=A0A1A2A3A4A5A6A7A8A9AAABACADAEAF
            slot0x1BKeyX=B0B1B2B3B4B5B6B7B8B9BABBBCBDBEBF
            slot0x2CKeyN=FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF
            slot0x1BKeyN=EEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEE
        """.trimIndent()
        val keySet = CtrKeySet.parseAesKeysText(aesKeysText)
        assertEquals(7, keySet.loadedKeyCount)
        assertNotNull(CtrKeySet.parseAesKeysText("generator=11223344556677889900AABBCCDDEEFF").generator)

        val titleIdLong = 0x0004000000ABCDEFL
        val titleSeed = ByteArray(16) { (0x50 + it).toByte() }
        // Build synthetic seeddb.bin (16-byte header + 1 x 32-byte entry)
        val seedDbBytes = ByteArray(16 + 32)
        val seedBuf = ByteBuffer.wrap(seedDbBytes).order(ByteOrder.LITTLE_ENDIAN)
        seedBuf.putInt(0, 1)
        seedBuf.putLong(16, titleIdLong)
        System.arraycopy(titleSeed, 0, seedDbBytes, 24, 16)
        val seedDb = SeedDb.parseBytes(seedDbBytes)
        assertEquals(1, seedDb.size)
        assertArrayEquals(titleSeed, seedDb.getSeed(titleIdLong))

        // Build synthetic plaintext NCCH:
        // 0x0000..0x01FF: NCCH header
        // 0x0200..0x09FF: ExHeader (0x800 bytes)
        // 0x0A00..0x11FF: ExeFS (0x800 bytes: 0x200 header + 0x200 icon + 0x400 .code)
        // 0x1200..0x15FF: RomFS (0x400 bytes)
        val ncchSize = 0x1600
        val plainNcch = ByteArray(ncchSize)
        val primaryKeyY = ByteArray(16) { (0xC0 + it).toByte() }
        System.arraycopy(primaryKeyY, 0, plainNcch, 0, 16)
        "NCCH".toByteArray().copyInto(plainNcch, 0x100)
        val ncchBuf = ByteBuffer.wrap(plainNcch).order(ByteOrder.LITTLE_ENDIAN)
        ncchBuf.putInt(0x104, ncchSize / 0x200)
        ncchBuf.putLong(0x108, titleIdLong) // partitionId
        ncchBuf.putShort(0x112, 0) // NCCH version 0 (must use same reversed-partitionId CTR as version 2)
        ncchBuf.putLong(0x118, titleIdLong) // programId
        "CTR-P-TEST".toByteArray().copyInto(plainNcch, 0x150)
        ncchBuf.putInt(0x180, 0x400) // exHeaderSize
        plainNcch[0x18B] = 0x0B // crypto method 0x0B -> slot 0x1B
        plainNcch[0x18F] = 0x20 // UsesSeedCrypto (NoCrypto bit 0x04 = 0)
        ncchBuf.putInt(0x1A0, 0x0A00 / 0x200) // exefsOffset
        ncchBuf.putInt(0x1A4, 0x0800 / 0x200) // exefsSize
        ncchBuf.putInt(0x1B0, 0x1200 / 0x200) // romfsOffset
        ncchBuf.putInt(0x1B4, 0x0400 / 0x200) // romfsSize

        val expectedExHeader = ByteArray(0x800) { (0x11 + (it % 53)).toByte() }
        System.arraycopy(expectedExHeader, 0, plainNcch, 0x200, 0x800)
        val exHdrHash = MessageDigest.getInstance("SHA-256").digest(expectedExHeader.copyOfRange(0, 0x400))
        System.arraycopy(exHdrHash, 0, plainNcch, 0x160, 0x20)

        // ExeFS header with "icon" (offset 0, size 0x200) and ".code" (offset 0x200, size 0x400)
        val exefsHdr = ByteArray(0x200)
        val exefsHdrBuf = ByteBuffer.wrap(exefsHdr).order(ByteOrder.LITTLE_ENDIAN)
        "icon".toByteArray().copyInto(exefsHdr, 0)
        exefsHdrBuf.putInt(8, 0)
        exefsHdrBuf.putInt(12, 0x200)
        ".code".toByteArray().copyInto(exefsHdr, 16)
        exefsHdrBuf.putInt(24, 0x200)
        exefsHdrBuf.putInt(28, 0x400)
        System.arraycopy(exefsHdr, 0, plainNcch, 0x0A00, 0x200)

        val expectedIcon = ByteArray(0x200) { (0x22 + (it % 41)).toByte() }
        val expectedCode = ByteArray(0x400) { (0x33 + (it % 71)).toByte() }
        val expectedRomFs = ByteArray(0x400) { (0x44 + (it % 89)).toByte() }
        System.arraycopy(expectedIcon, 0, plainNcch, 0x0C00, 0x200)
        System.arraycopy(expectedCode, 0, plainNcch, 0x0E00, 0x400)
        System.arraycopy(expectedRomFs, 0, plainNcch, 0x1200, 0x400)

        // Encrypt NCCH Layer 2 (AES-128-CTR)
        val encNcch = plainNcch.copyOf()
        val primaryKey = keySet.getNormalKey(0x2C, primaryKeyY)
        val sha = MessageDigest.getInstance("SHA-256").apply {
            update(primaryKeyY)
            update(titleSeed)
        }.digest().copyOfRange(0, 16)
        val secondaryKey = keySet.getNormalKey(0x1B, sha)
        val partIdBytes = plainNcch.copyOfRange(0x108, 0x110)

        fun aesCtr(data: ByteArray, offset: Int, len: Int, key: ByteArray, ctr: ByteArray) {
            val c = Cipher.getInstance("AES/CTR/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ctr))
            val out = c.doFinal(data, offset, len)
            System.arraycopy(out, 0, data, offset, len)
        }

        val exHdrCtr = NcchDecryptor.buildNcchCounter(0, partIdBytes, 1, 0x200)
        aesCtr(encNcch, 0x200, 0x800, primaryKey, exHdrCtr)
        val exefsCtr = NcchDecryptor.buildNcchCounter(0, partIdBytes, 2, 0x0A00)
        // ExeFS header + icon use primaryKey
        aesCtr(encNcch, 0x0A00, 0x400, primaryKey, exefsCtr)
        // .code uses secondaryKey at block offset 0x400 / 16
        aesCtr(encNcch, 0x0E00, 0x400, secondaryKey, NcchDecryptor.addCounter(exefsCtr, 0x400L / 16L))
        val romfsCtr = NcchDecryptor.buildNcchCounter(0, partIdBytes, 3, 0x1200)
        aesCtr(encNcch, 0x1200, 0x400, secondaryKey, romfsCtr)

        // Encrypt CIA Layer 1 (AES-128-CBC with Title Key)
        val titleKey = ByteArray(16) { (0x70 + it).toByte() }
        val ciaIv = ByteArray(16) // contentIndex = 0
        val ciaCipher = Cipher.getInstance("AES/CBC/NoPadding")
        ciaCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(titleKey, "AES"), IvParameterSpec(ciaIv))
        val encCiaContent = ciaCipher.doFinal(encNcch)

        // Build CIA Ticket (sigType 0x00010004 -> sigBody 0x13C, bodyStart = 0x140)
        val ticketSize = 0x350
        val ticket = ByteArray(ticketSize)
        val tikBuf = ByteBuffer.wrap(ticket).order(ByteOrder.BIG_ENDIAN)
        tikBuf.putInt(0, 0x00010004)
        val tidBe = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(titleIdLong).array()
        System.arraycopy(tidBe, 0, ticket, 0x140 + 0x9C, 8)
        ticket[0x140 + 0xB1] = 0 // commonKeyIndex = 0

        val tikIv = ByteArray(16)
        System.arraycopy(tidBe, 0, tikIv, 0, 8)
        val tikCipher = Cipher.getInstance("AES/CBC/NoPadding")
        tikCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keySet.getCommonKey(0), "AES"), IvParameterSpec(tikIv))
        val encTitleKey = tikCipher.doFinal(titleKey)
        System.arraycopy(encTitleKey, 0, ticket, 0x140 + 0x7F, 16)

        // Build CIA TMD (sigType 0x00010004 -> tmdHeaderStart = 0x140, 1 encrypted content chunk)
        val tmdSize = 0x140 + 0xC4 + (64 * 36) + 48
        val tmd = ByteArray(tmdSize)
        val tmdBuf = ByteBuffer.wrap(tmd).order(ByteOrder.BIG_ENDIAN)
        tmdBuf.putInt(0, 0x00010004)
        tmdBuf.putLong(0x140 + 0x4C, titleIdLong)
        tmdBuf.putShort(0x140 + 0x9E, 1)
        val chunkOff = 0x140 + 0xC4 + (64 * 36)
        tmdBuf.putInt(chunkOff, 0) // contentId
        tmdBuf.putShort(chunkOff + 4, 0) // index = 0
        tmdBuf.putShort(chunkOff + 6, 0x0001) // encrypted flag set
        tmdBuf.putLong(chunkOff + 8, encCiaContent.size.toLong())

        // Assemble CIA file
        fun align64(n: Int) = (n + 63) and 63.inv()
        val certSize = 0x100
        val ciaFile = tempFolder.newFile("encrypted_seed.cia")
        FileOutputStream(ciaFile).use { out ->
            val hdr = ByteArray(0x2020)
            val hdrBuf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            hdrBuf.putInt(0, 0x2020)
            hdrBuf.putInt(8, certSize)
            hdrBuf.putInt(12, ticketSize)
            hdrBuf.putInt(16, tmdSize)
            hdrBuf.putLong(24, encCiaContent.size.toLong())
            out.write(hdr)
            out.write(ByteArray(align64(0x2020) - 0x2020))
            out.write(ByteArray(align64(certSize)))
            out.write(ticket)
            out.write(ByteArray(align64(ticketSize) - ticketSize))
            out.write(tmd)
            out.write(ByteArray(align64(tmdSize) - tmdSize))
            out.write(encCiaContent)
        }

        // Convert with keySet + seedDb -> decrypted CCI!
        val cciOut = tempFolder.newFile("decrypted_out.cci")
        val res = CiaToCciConverter.convert(
            ciaFile = ciaFile,
            cciOutput = cciOut,
            keySet = keySet,
            seedDb = seedDb,
            scratchDir = tempFolder.newFolder("dec_scratch")
        )
        assertEquals("0004000000ABCDEF", res.titleId)
        assertEquals(1, res.partitionCount)
        assertEquals(1, res.decryptedPartitions)

        val inspected = RomInspector.inspect(cciOut)
        assertEquals(ConsolePlatform.NINTENDO_3DS, inspected.platform)
        assertEquals(RomFormat.CCI, inspected.format)
        assertEquals("CTR-P-TEST", inspected.productCode)
        assertEquals(false, inspected.isEncrypted)

        // Verify decrypted ExHeader, icon, .code, and RomFS inside CCI at partition 0 (offset 0x4000)
        val cciBytes = cciOut.readBytes()
        val p0 = 0x4000
        assertArrayEquals(expectedExHeader, cciBytes.copyOfRange(p0 + 0x200, p0 + 0xA00))
        assertArrayEquals(expectedIcon, cciBytes.copyOfRange(p0 + 0xC00, p0 + 0xE00))
        assertArrayEquals(expectedCode, cciBytes.copyOfRange(p0 + 0xE00, p0 + 0x1200))
        assertArrayEquals(expectedRomFs, cciBytes.copyOfRange(p0 + 0x1200, p0 + 0x1600))
    }

    @Test
    fun testCciDirectRomFsExtractAndRepack() {
        val scratch = tempFolder.newFolder("cci_romfs_scratch")
        val origRomFsSrc = tempFolder.newFolder("orig_romfs_src")
        File(origRomFsSrc, "textures/hero.bin").apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(128) { it.toByte() })
        }
        File(origRomFsSrc, "text/msg.txt").apply {
            parentFile.mkdirs()
            writeText("Original dialog")
        }

        // Build initial IVFC RomFS
        val origIvfc = tempFolder.newFile("orig.ivfc")
        val ivfcRes = CciRomFsManager.buildIvfcRomFs(origRomFsSrc, origIvfc, scratch)
        val ivfcBytes = origIvfc.readBytes()

        // Build Partition 0 NCCH (decrypted, NoCrypto=0x04) with RomFS at offset 0x400
        val romFsOffInNcch = 0x400
        val part0Size = romFsOffInNcch + ((ivfcBytes.size + 0x1FF) and 0x1FF.inv())
        val part0 = ByteArray(part0Size)
        "NCCH".toByteArray().copyInto(part0, 0x100)
        val ncchBuf = ByteBuffer.wrap(part0).order(ByteOrder.LITTLE_ENDIAN)
        ncchBuf.putInt(0x104, part0Size / 0x200)
        ncchBuf.putLong(0x118, 0x0004000000112233L)
        "CTR-P-RMFS".toByteArray().copyInto(part0, 0x150)
        part0[0x18F] = 0x04 // NoCrypto (decrypted)
        ncchBuf.putInt(0x1B0, romFsOffInNcch / 0x200)
        ncchBuf.putInt(0x1B4, (part0Size - romFsOffInNcch) / 0x200)
        ncchBuf.putInt(0x1B8, (ivfcRes.hashRegionSizeBytes / 0x200).toInt())
        System.arraycopy(ivfcRes.hashRegionSha256, 0, part0, 0x1E0, 0x20)
        System.arraycopy(ivfcBytes, 0, part0, romFsOffInNcch, ivfcBytes.size)

        // Build secondary Partition 1 (e.g. Manual CFA) to verify preservation
        val part1 = ByteArray(0x400) { 0x5A.toByte() }
        "NCCH".toByteArray().copyInto(part1, 0x100)

        // Assemble decrypted CCI
        val cciFile = tempFolder.newFile("game_with_romfs.cci")
        val preamble = ByteArray(0x4000)
        "NCSD".toByteArray().copyInto(preamble, 0x100)
        val ncsdBuf = ByteBuffer.wrap(preamble).order(ByteOrder.LITTLE_ENDIAN)
        val part0Units = part0Size / 0x200
        val part1Units = part1.size / 0x200
        ncsdBuf.putInt(0x104, 0x20 + part0Units + part1Units)
        ncsdBuf.putLong(0x108, 0x0004000000112233L)
        ncsdBuf.putInt(0x120, 0x20)
        ncsdBuf.putInt(0x124, part0Units)
        ncsdBuf.putInt(0x128, 0x20 + part0Units)
        ncsdBuf.putInt(0x12C, part1Units)
        FileOutputStream(cciFile).use { out ->
            out.write(preamble)
            out.write(part0)
            out.write(part1)
        }

        // 1. Locate & extract directly from .cci
        val loc = CciRomFsManager.locateRomFs(cciFile)
        assertEquals(RomFsSourceKind.NCSD_CCI, loc.kind)
        val extractedDir = tempFolder.newFolder("extracted_from_cci")
        val count = RomFsArchive.extractAll(cciFile, extractedDir, loc.level3Offset)
        assertEquals(2, count)
        assertEquals("Original dialog", File(extractedDir, "text/msg.txt").readText())

        // 2. Modify & add files, then repack straight back into a new .cci
        File(extractedDir, "text/msg.txt").writeText("Modded dialog — RomBench!")
        File(extractedDir, "textures/new_logo.bin").writeBytes(ByteArray(5000) { (it % 251).toByte() })

        val repackedCci = tempFolder.newFile("game_repacked.cci")
        val repackRes = CciRomFsManager.repackCciWithRomFs(cciFile, extractedDir, repackedCci, scratch)
        assertEquals(2, repackRes.partitionCount)

        // 3. Re-inspect repacked .cci and re-extract RomFS to verify integrity
        val info = RomInspector.inspect(repackedCci)
        assertEquals(RomFormat.CCI, info.format)
        assertEquals("CTR-P-RMFS", info.productCode)
        assertEquals(false, info.isEncrypted)
        assertEquals("2", info.details["Partitions"])

        val repackedLoc = CciRomFsManager.locateRomFs(repackedCci)
        val verifyDir = tempFolder.newFolder("verify_repacked_cci")
        val verifyCount = RomFsArchive.extractAll(repackedCci, verifyDir, repackedLoc.level3Offset)
        assertEquals(3, verifyCount)
        assertEquals("Modded dialog — RomBench!", File(verifyDir, "text/msg.txt").readText())
        assertEquals(5000L, File(verifyDir, "textures/new_logo.bin").length())
    }
}



