package com.rombench.core

import com.rombench.core.converter.BatchZipProcessor
import com.rombench.core.converter.CiaToCciConverter
import com.rombench.core.converter.CsoConverter
import com.rombench.core.inspector.ConsolePlatform
import com.rombench.core.inspector.RomFormat
import com.rombench.core.inspector.RomInspector
import com.rombench.core.inspector.TitleType3ds
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.rombench.core.patcher.BpsPatcher
import com.rombench.core.patcher.IpsPatcher
import com.rombench.core.patcher.LayeredFsManager
import com.rombench.core.textures.Pica200Format
import com.rombench.core.textures.Pica200TextureCodec
import com.rombench.core.textures.RomFsArchive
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
}

