package com.rombench.app.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rombench.app.jni.Cia3dsBridge
import com.rombench.app.service.ConversionForegroundService
import com.rombench.app.util.LogStream
import com.rombench.app.util.SafFileHelper
import com.rombench.app.util.SpaceCheck
import com.rombench.app.util.SpaceCheckResult
import com.rombench.core.converter.BatchZipProcessor
import com.rombench.core.converter.CiaToCciConverter
import com.rombench.core.converter.ConverterCapability
import com.rombench.core.converter.CsoConverter
import com.rombench.core.converter.NativeToolRegistry
import com.rombench.core.crypto.CtrKeySet
import com.rombench.core.crypto.SeedDb
import com.rombench.core.inspector.OutputFormat3ds
import com.rombench.core.inspector.RomInfo
import com.rombench.core.inspector.RomInspector
import com.rombench.core.inspector.DumpVerifier
import com.rombench.core.inspector.GameIdentityReader
import com.rombench.core.inspector.TitleType3ds
import com.rombench.core.patcher.BpsPatcher
import com.rombench.core.patcher.IpsPatcher
import com.rombench.core.patcher.LayeredFsManager
import com.rombench.core.patcher.LayeredFsMod
import com.rombench.core.patcher.ModConflict
import com.rombench.core.textures.CciRomFsManager
import com.rombench.core.textures.EmulatorTextureProfile
import com.rombench.core.textures.RomFsArchive
import com.rombench.core.textures.RomFsEntry
import com.rombench.core.textures.RomFsLocation
import com.rombench.core.textures.RomFsSourceKind
import com.rombench.core.textures.TexturePackManager
import com.rombench.core.textures.TexturePackSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import com.rombench.core.assets.GameAssetConverter

data class RomBenchUiState(
    val isBusy: Boolean = false,
    val progress: Float = 0f,
    val statusMessage: String = "Ready",
    val lastError: String? = null,
    val lastSuccessMessage: String? = null,
    val spaceWarning: String? = null,

    // Inspector
    val inspectedRom: RomInfo? = null,
    val inspectedFile: File? = null,
    /** Name / publisher / icon read from inside the inspected file. */
    val gameIdentity: com.rombench.core.inspector.GameIdentity? = null,
    /** Game names the imported DATs give for the file's serial / product code. */
    val knownAs: List<String> = emptyList(),
    val dats: List<com.rombench.core.inspector.DumpVerifier.DatInfo> = emptyList(),
    /** Result of the last dump check: true = verified, false = no match, null = info. */
    val verifyOk: Boolean? = null,
    val verifyMessage: String? = null,

    // Converter & 3DS decryption workflow
    val capabilities: List<ConverterCapability> = NativeToolRegistry.listCapabilities(),
    val selectedConverterId: String = "cia_to_cci",
    val selectedOutputFormat3ds: OutputFormat3ds = OutputFormat3ds.CCI,
    val batchGroupedSubfolder: Boolean = true,
    val cia3dsNativeAvailable: Boolean = Cia3dsBridge.isNativeAvailable,
    val hasUserAesKeys: Boolean = false,
    val aesKeyCount: Int = 0,
    val hasUserSeedDb: Boolean = false,
    val seedCount: Int = 0,
    val pendingOutputFile: File? = null,
    val pendingOutputSuggestedName: String? = null,
    val lastBatchOutputDir: File? = null,

    // Textures & RomFS
    val romFsFile: File? = null,
    val romFsLocation: RomFsLocation? = null,
    val romFsEntries: List<RomFsEntry> = emptyList(),
    val extractedRomFsDir: File? = null,
    val extractedRomFsTreeUri: Uri? = null,
    val extractedRomFsSubFolder: String? = null,
    val extractedRomFsDisplayPath: String? = null,
    val selectedTextureProfile: EmulatorTextureProfile = EmulatorTextureProfile.AZAHAR_CITRA,
    val texturePacks: List<TexturePackSummary> = emptyList(),
    val convertedAssetsDisplayPath: String? = null,
    val convertedAssetsSummary: String? = null,

    // Patcher & LayeredFS
    val baseRomFile: File? = null,
    val patchFile: File? = null,
    val layeredFsTitleId: String = "0004000000000000",
    val layeredFsMods: List<LayeredFsMod> = emptyList(),
    val modConflicts: List<ModConflict> = emptyList()
)

class RomBenchViewModel(application: Application) : AndroidViewModel(application) {

    private companion object {
        const val CONVERTED_SUBFOLDER = "RomBench_converted"
    }

    private val initialKeySet = runCatching {
        val f = File(application.filesDir, "keys/aes_keys.txt")
        if (f.exists() && f.length() > 0L) CtrKeySet.parseAesKeys(f) else null
    }.getOrNull()

    private val initialSeedDb = runCatching {
        val f = Cia3dsBridge.getUserSeedDbFile(application)
        if (f.exists() && f.length() > 0L) SeedDb.parse(f) else null
    }.getOrNull()

    private val _uiState = MutableStateFlow(
        RomBenchUiState(
            hasUserAesKeys = initialKeySet != null && initialKeySet.loadedKeyCount > 0,
            aesKeyCount = initialKeySet?.loadedKeyCount ?: 0,
            hasUserSeedDb = initialSeedDb != null && initialSeedDb.size > 0,
            seedCount = initialSeedDb?.size ?: 0
        )
    )
    val uiState: StateFlow<RomBenchUiState> = _uiState.asStateFlow()

    val logLines: StateFlow<List<String>> = LogStream.lines

    private val appContext get() = getApplication<Application>()

    init {
        Cia3dsBridge.registerWithCoreRegistry()
        refreshDats()
    }

    private val datDir get() = File(appContext.filesDir, "dats")

    private fun refreshDats() {
        _uiState.update { it.copy(dats = runCatching { DumpVerifier.list(datDir) }.getOrDefault(emptyList())) }
    }

    /** Imports a No-Intro / Redump .dat (or a .zip of them) the user picked. */
    fun importDat(uri: Uri) {
        runTask("Importing DAT...") {
            val tmp = SafFileHelper.copyUriToWorkFile(appContext, uri, "dat_import")
            try {
                val added = DumpVerifier.importDat(tmp, SafFileHelper.getDisplayName(appContext, uri), datDir)
                refreshDats()
                _uiState.update { it.copy(lastSuccessMessage = "Added " + added.joinToString { d -> "${d.name} (${d.entries} games)" }) }
            } finally { tmp.delete() }
        }
    }

    /** Downloads a No-Intro / Redump DAT copy from libretro-database. */
    fun downloadDat(preset: DumpVerifier.DatPreset) {
        runTask("Downloading ${preset.label} DAT...") {
            val tmp = File(appContext.cacheDir, "dat_download_${System.nanoTime()}.dat")
            try {
                val conn = (java.net.URL(preset.url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 15000; readTimeout = 30000
                }
                try {
                    require(conn.responseCode == 200) { "Download failed (HTTP ${conn.responseCode})" }
                    val total = conn.contentLengthLong
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024); var done = 0L
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                out.write(buf, 0, n); done += n
                                if (total > 0) emitProgress(done.toFloat() / total, "Downloading ${preset.label} DAT…", "Downloading DAT")
                            }
                        }
                    }
                } finally { conn.disconnect() }
                val added = DumpVerifier.importDat(tmp, preset.path.substringAfterLast('/') + ".dat", datDir)
                refreshDats()
                _uiState.update { it.copy(lastSuccessMessage = "Added " + added.joinToString { d -> "${d.name} (${d.entries} games)" }) }
            } finally { tmp.delete() }
        }
    }

    fun removeDat(info: DumpVerifier.DatInfo) {
        info.file.delete()
        refreshDats()
    }

    /** Hashes the inspected file and looks it up in the imported DATs. */
    fun checkDump() {
        val file = _uiState.value.inspectedFile ?: return
        runTask("Checking dump...") {
            val r = DumpVerifier.verify(file, datDir) { p -> emitProgress(p, "Hashing ${file.name}…", "Checking dump") }
            val (ok, msg) = when (r) {
                is DumpVerifier.Result.Match -> true to "Verified good dump: ${r.game}\nMatches ${r.datName}\nSHA-1 ${r.sha1}"
                is DumpVerifier.Result.NoMatch -> false to "No match. ${r.sameSizeCandidates} DAT entr${if (r.sameSizeCandidates == 1) "y has" else "ies have"} this size, but the contents differ. It may be a bad or modified dump.\nCRC32 ${r.crc} • SHA-1 ${r.sha1}"
                DumpVerifier.Result.NoSizeMatch -> null to "Not in your DATs. No entry has this exact size. Decrypted, trimmed, patched or converted files (CIA→CCI, CSO, CHD, RVZ) never match; only original dumps do. You may also need the DAT for this system."
                DumpVerifier.Result.NoDats -> null to "No DATs yet. Add one in Settings → Dump Check Databases."
            }
            LogStream.append("Dump check ${file.name}: ${msg.lineSequence().first()}")
            _uiState.update { it.copy(verifyOk = ok, verifyMessage = msg) }
        }
    }

    private fun getUserAesKeysFile(): File = File(appContext.filesDir, "keys/aes_keys.txt")

    private fun loadUserKeySetOrNull(): CtrKeySet? {
        val file = getUserAesKeysFile()
        if (!file.exists() || file.length() == 0L) return null
        return CtrKeySet.parseAesKeys(file).takeIf { it.loadedKeyCount > 0 }
    }

    private fun loadUserSeedDbOrNull(): SeedDb? {
        val file = Cia3dsBridge.getUserSeedDbFile(appContext)
        if (!file.exists() || file.length() == 0L) return null
        return SeedDb.parse(file)
    }

    fun clearBanner() {
        _uiState.update { it.copy(lastError = null, lastSuccessMessage = null, spaceWarning = null) }
    }

    fun clearLogs() {
        LogStream.clear()
    }

    fun inspectUri(uri: Uri) {
        runTask("Inspecting ROM...") {
            val file = SafFileHelper.copyUriToWorkFile(appContext, uri, "inspect")
            val info = RomInspector.inspect(file)
            val identity = GameIdentityReader.read(file, info)
            val knownAs = DumpVerifier.serialCandidates(info, identity)
                .firstNotNullOfOrNull { sc -> DumpVerifier.lookupSerial(datDir, sc).takeIf { it.isNotEmpty() } } ?: emptyList()
            val titleType = TitleType3ds.fromTitleId(info.titleId)
            LogStream.append("Inspected ${info.fileName}: ${info.platform.displayName} (${info.format.label}), TitleType=${titleType.displayName}")
            _uiState.update {
                it.copy(
                    inspectedRom = info,
                    inspectedFile = file,
                    gameIdentity = identity,
                    knownAs = knownAs,
                    verifyOk = null,
                    verifyMessage = null,
                    layeredFsTitleId = info.titleId ?: it.layeredFsTitleId,
                    lastSuccessMessage = "Detected ${info.platform.displayName} • ${info.format.label}"
                )
            }
        }
    }

    fun selectConverter(converterId: String) {
        _uiState.update { it.copy(selectedConverterId = converterId) }
    }

    fun selectOutputFormat3ds(format: OutputFormat3ds) {
        _uiState.update { it.copy(selectedOutputFormat3ds = format) }
    }

    fun setBatchGroupedSubfolder(grouped: Boolean) {
        _uiState.update { it.copy(batchGroupedSubfolder = grouped) }
    }

    fun importAesKeys(uri: Uri) {
        runTask("Importing aes_keys.txt...") {
            val temp = SafFileHelper.copyUriToWorkFile(appContext, uri, "keys_tmp")
            val parsed = try {
                CtrKeySet.parseAesKeys(temp)
            } finally {
                // Keep temp until copied below if valid
            }
            require(parsed.loadedKeyCount > 0) {
                temp.delete()
                "No valid 3DS AES keys found in file. Expected Citra/Azahar aes_keys.txt format (e.g. generator=..., slot0x2CKeyX=..., common0=...)."
            }
            val dest = getUserAesKeysFile()
            dest.parentFile?.mkdirs()
            temp.copyTo(dest, overwrite = true)
            temp.delete()
            LogStream.append("Imported aes_keys.txt (${parsed.loadedKeyCount} key entries loaded)")
            _uiState.update {
                it.copy(
                    hasUserAesKeys = true,
                    aesKeyCount = parsed.loadedKeyCount,
                    lastSuccessMessage = "Imported aes_keys.txt (${parsed.loadedKeyCount} keys loaded)"
                )
            }
        }
    }

    fun importSeedDb(uri: Uri) {
        runTask("Importing seeddb.bin...") {
            val temp = SafFileHelper.copyUriToWorkFile(appContext, uri, "keys_tmp")
            val parsed = try {
                SeedDb.parse(temp)
            } catch (e: Exception) {
                temp.delete()
                throw e
            }
            val dest = Cia3dsBridge.getUserSeedDbFile(appContext)
            dest.parentFile?.mkdirs()
            temp.copyTo(dest, overwrite = true)
            temp.delete()
            LogStream.append("Imported seeddb.bin (${parsed.size} title seeds, ${RomInspector.formatBytes(dest.length())})")
            _uiState.update {
                it.copy(
                    hasUserSeedDb = true,
                    seedCount = parsed.size,
                    lastSuccessMessage = "Imported seeddb.bin (${parsed.size} title seeds)"
                )
            }
        }
    }

    fun runConversion(inputUri: Uri) {
        val converterId = _uiState.value.selectedConverterId
        val outFormat3ds = _uiState.value.selectedOutputFormat3ds
        runTask("Preparing input file...", useForegroundService = true) {
            val inputFile = SafFileHelper.copyUriToWorkFile(appContext, inputUri, "convert_in")
            val headroom = if (converterId == "cia_to_cci") {
                SpaceCheck.NCSD_HEADROOM_MULTIPLIER
            } else {
                SpaceCheck.STANDARD_HEADROOM_MULTIPLIER
            }
            when (val sc = SpaceCheck.checkCacheSpace(appContext, inputFile.length(), headroom)) {
                is SpaceCheckResult.Low -> {
                    LogStream.append("WARNING: ${sc.warningMessage()}")
                    _uiState.update { it.copy(spaceWarning = sc.warningMessage()) }
                }
                else -> Unit
            }

            val outDir = File(appContext.cacheDir, "convert_out").apply { mkdirs() }
            val baseName = inputFile.nameWithoutExtension
            LogStream.append("Starting $converterId on ${inputFile.name} (${RomInspector.formatBytes(inputFile.length())})")

            when (converterId) {
                "cia_to_cci" -> {
                    val info = RomInspector.inspect(inputFile)
                    val titleType = TitleType3ds.fromTitleId(info.titleId)
                    if (!titleType.supportsCciOutput && outFormat3ds != OutputFormat3ds.CIA) {
                        LogStream.append("Note: ${titleType.displayName} (${info.titleId}) is non-cartridge content; .cia is recommended over .${outFormat3ds.extension}.")
                    }
                    val keySet = loadUserKeySetOrNull()
                    val seedDb = loadUserSeedDbOrNull()
                    val decryptScratch = File(appContext.cacheDir, "cia_decrypt_tmp").apply { mkdirs() }
                    val targetExt = if (outFormat3ds == OutputFormat3ds.THREE_DS) "3ds" else "cci"
                    val outFile = File(outDir, "$baseName.$targetExt")
                    val res = CiaToCciConverter.convert(
                        ciaFile = inputFile,
                        cciOutput = outFile,
                        keySet = keySet,
                        seedDb = seedDb,
                        scratchDir = decryptScratch
                    ) { p, msg ->
                        emitProgress(p, msg, "Converting ${inputFile.name}")
                    }
                    val decNote = if (res.decryptedPartitions > 0) ", decrypted ${res.decryptedPartitions} partition(s)" else ""
                    LogStream.append("✓ Converted ${res.titleId} (${res.partitionCount} partition(s)$decNote, ${RomInspector.formatBytes(res.outputSizeBytes)})")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = "$baseName.$targetExt",
                            lastSuccessMessage = "Converted ${res.titleId} (${res.partitionCount} partition(s)$decNote, ${RomInspector.formatBytes(res.outputSizeBytes)})"
                        )
                    }
                }
                "cci_trim" -> {
                    val outFile = File(outDir, "${baseName}_trimmed.cci")
                    val res = CiaToCciConverter.trimCci(inputFile, outFile) { p, msg ->
                        emitProgress(p, msg, "Trimming ${inputFile.name}")
                    }
                    LogStream.append("✓ Trimmed ${RomInspector.formatBytes(res.bytesSaved)} of unused padding")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = "${baseName}_trimmed.cci",
                            lastSuccessMessage = "Trimmed ${RomInspector.formatBytes(res.bytesSaved)} of unused padding"
                        )
                    }
                }
                "iso_to_cso" -> {
                    val outFile = File(outDir, "$baseName.cso")
                    val res = CsoConverter.compressIsoToCso(inputFile, outFile) { p, msg ->
                        emitProgress(p, msg, "Compressing ${inputFile.name}")
                    }
                    val saved = (res.inputSizeBytes - res.outputSizeBytes).coerceAtLeast(0L)
                    LogStream.append("✓ Compressed to CSO (saved ${RomInspector.formatBytes(saved)})")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = "$baseName.cso",
                            lastSuccessMessage = "Compressed to CSO (saved ${RomInspector.formatBytes(saved)})"
                        )
                    }
                }
                "cso_to_iso" -> {
                    val outFile = File(outDir, "$baseName.iso")
                    val res = CsoConverter.decompressCsoToIso(inputFile, outFile) { p, msg ->
                        emitProgress(p, msg, "Decompressing ${inputFile.name}")
                    }
                    LogStream.append("✓ Decompressed to ISO (${RomInspector.formatBytes(res.outputSizeBytes)})")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = "$baseName.iso",
                            lastSuccessMessage = "Decompressed to ISO (${RomInspector.formatBytes(res.outputSizeBytes)})"
                        )
                    }
                }
                else -> {
                    val bridge = NativeToolRegistry.get(converterId)
                        ?: error("This converter requires an optional NDK native library plugin.")
                    val outFile = File(outDir, "$baseName.out")
                    bridge.execute(inputFile, outFile, emptyMap()) { p, msg ->
                        emitProgress(p, msg, "Converting ${inputFile.name}")
                    }
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = outFile.name,
                            lastSuccessMessage = "Native conversion finished"
                        )
                    }
                }
            }
        }
    }

    /**
     * Lazy batch .zip converter inspired by cia3ds-android: extracts one ROM entry at a time
     * to minimize cache pressure, converts it, and writes outputs to app storage.
     */
    fun runBatchZipConversion(zipUri: Uri, outputTreeUri: Uri) {
        val converterId = _uiState.value.selectedConverterId
        val grouped = _uiState.value.batchGroupedSubfolder
        val outExt3ds = if (_uiState.value.selectedOutputFormat3ds == OutputFormat3ds.THREE_DS) "3ds" else "cci"

        runTask("Scanning .zip archive...", useForegroundService = true) {
            val zipFile = SafFileHelper.copyUriToWorkFile(appContext, zipUri, "batch_zip")
            SafFileHelper.tryTakePersistablePermission(appContext, outputTreeUri)
            val outRoot = File(appContext.cacheDir, "batch_out_${System.nanoTime()}").apply { mkdirs() }
            val scratch = File(appContext.cacheDir, "batch_scratch").apply { mkdirs() }

            val allowedExts = when (converterId) {
                "cia_to_cci" -> setOf("cia")
                "cci_trim" -> setOf("cci", "3ds")
                "iso_to_cso" -> setOf("iso")
                "cso_to_iso" -> setOf("cso")
                else -> setOf("cia", "3ds", "cci", "iso", "cso")
            }

            val keySet = loadUserKeySetOrNull()
            val seedDb = loadUserSeedDbOrNull()
            val batchResult = BatchZipProcessor.processZipLazily(
                zipFile = zipFile,
                outputDir = outRoot,
                scratchDir = scratch,
                allowedExtensions = allowedExts,
                groupedSubfolder = grouped,
                log = { line -> LogStream.append(line) },
                listener = { p, msg -> emitProgress(p, msg, "Batch Zip: ${zipFile.name}") }
            ) { extracted, targetDir, _ ->
                val stem = extracted.nameWithoutExtension
                when (converterId) {
                    "cia_to_cci" -> {
                        val dst = File(targetDir, "$stem.$outExt3ds")
                        CiaToCciConverter.convert(
                            ciaFile = extracted,
                            cciOutput = dst,
                            keySet = keySet,
                            seedDb = seedDb,
                            scratchDir = scratch
                        )
                        dst
                    }
                    "cci_trim" -> {
                        val dst = File(targetDir, "${stem}_trimmed.cci")
                        CiaToCciConverter.trimCci(extracted, dst)
                        dst
                    }
                    "iso_to_cso" -> {
                        val dst = File(targetDir, "$stem.cso")
                        CsoConverter.compressIsoToCso(extracted, dst)
                        dst
                    }
                    "cso_to_iso" -> {
                        val dst = File(targetDir, "$stem.iso")
                        CsoConverter.decompressCsoToIso(extracted, dst)
                        dst
                    }
                    else -> error("Batch mode requires a built-in converter")
                }
            }

            try {
                val produced = outRoot.walkTopDown().count { it.isFile }
                var saved = 0
                val folderName = "${zipFile.nameWithoutExtension}_converted"
                if (produced > 0) {
                    saved = SafFileHelper.copyDirectoryToTreeUri(appContext, outRoot, outputTreeUri, folderName) { p, msg ->
                        emitProgress(p, msg, "Saving batch results")
                    }.first
                }
                val where = "${SafFileHelper.getTreeDisplayName(appContext, outputTreeUri)}/$folderName"
                LogStream.append("✓ Saved $saved file(s) to $where")
                _uiState.update {
                    it.copy(
                        lastSuccessMessage = "Batch complete: ${batchResult.succeeded}/${batchResult.totalMatched} converted (${batchResult.failed} failed)" +
                            if (saved > 0) " • saved to $where" else ""
                    )
                }
            } finally {
                outRoot.deleteRecursively()
                zipFile.delete()
            }
        }
    }

    fun exportPendingOutput(targetUri: Uri) {
        val file = _uiState.value.pendingOutputFile ?: return
        runTask("Saving output file...") {
            SafFileHelper.copyFileToUri(appContext, file, targetUri)
            LogStream.append("Exported ${file.name} to user storage")
            _uiState.update {
                it.copy(lastSuccessMessage = "Saved ${file.name} successfully")
            }
        }
    }

    fun loadRomFs(uri: Uri) {
        runTask("Scanning RomFS container...") {
            val file = SafFileHelper.copyUriToWorkFile(appContext, uri, "romfs")
            val location = CciRomFsManager.locateRomFs(file)
            val entries = RomFsArchive.listEntries(file, location.level3Offset)
            LogStream.append("Loaded ${location.kind.label} ${file.name} (${entries.size} RomFS entries)")
            _uiState.update {
                it.copy(
                    romFsFile = file,
                    romFsLocation = location,
                    romFsEntries = entries,
                    extractedRomFsDir = null,
                    extractedRomFsTreeUri = null,
                    extractedRomFsSubFolder = null,
                    extractedRomFsDisplayPath = null,
                    lastSuccessMessage = "Loaded ${location.kind.label} with ${entries.size} RomFS files"
                )
            }
        }
    }

    fun extractCurrentRomFsToTree(targetTreeUri: Uri) {
        val loc = _uiState.value.romFsLocation ?: return
        runTask("Extracting RomFS to selected folder...", useForegroundService = true) {
            SafFileHelper.tryTakePersistablePermission(appContext, targetTreeUri)
            val tempExtractDir = File(appContext.cacheDir, "romfs_extract_tmp_${System.nanoTime()}")
            try {
                val count = RomFsArchive.extractAll(loc.sourceFile, tempExtractDir, loc.level3Offset) { p, msg ->
                    emitProgress(p * 0.45f, msg, "Extracting RomFS")
                }
                val subFolderName = "${loc.sourceFile.nameWithoutExtension}_romfs"
                val (exportedCount, _) = SafFileHelper.copyDirectoryToTreeUri(
                    context = appContext,
                    sourceDir = tempExtractDir,
                    targetTreeUri = targetTreeUri,
                    subFolderName = subFolderName
                ) { p, msg ->
                    emitProgress(0.45f + p * 0.55f, msg, "Exporting RomFS to folder")
                }
                val parentName = SafFileHelper.getTreeDisplayName(appContext, targetTreeUri)
                val displayPath = "$parentName/$subFolderName"
                LogStream.append("✓ Extracted $exportedCount/$count files to $displayPath")
                _uiState.update {
                    it.copy(
                        extractedRomFsTreeUri = targetTreeUri,
                        extractedRomFsSubFolder = subFolderName,
                        extractedRomFsDisplayPath = displayPath,
                        lastSuccessMessage = "Extracted $exportedCount files to $displayPath"
                    )
                }
            } finally {
                tempExtractDir.deleteRecursively()
            }
        }
    }

    fun repackRomFsFromTree(pickedTreeUri: Uri? = null) {
        val loc = _uiState.value.romFsLocation ?: return
        val parentTreeUri = pickedTreeUri ?: _uiState.value.extractedRomFsTreeUri ?: return
        val subFolderName = if (pickedTreeUri == null) _uiState.value.extractedRomFsSubFolder else null

        runTask("Reading modified RomFS folder...", useForegroundService = true) {
            SafFileHelper.tryTakePersistablePermission(appContext, parentTreeUri)
            val rootDoc = androidx.documentfile.provider.DocumentFile.fromTreeUri(appContext, parentTreeUri)
                ?: error("Cannot access selected RomFS folder.")
            val sourceDoc = if (subFolderName != null) {
                rootDoc.findFile(subFolderName)?.takeIf { it.isDirectory }
                    ?: error("Subfolder '$subFolderName' no longer exists in the selected folder.")
            } else {
                rootDoc
            }

            val scratchInputDir = File(appContext.cacheDir, "romfs_repack_in_${System.nanoTime()}")
            val scratchWorkDir = File(appContext.cacheDir, "romfs_repack_tmp").apply { mkdirs() }
            try {
                val fileCount = SafFileHelper.copyDocumentTreeToDirectory(
                    context = appContext,
                    sourceDoc = sourceDoc,
                    targetDir = scratchInputDir
                ) { p, msg ->
                    emitProgress(p * 0.35f, msg, "Reading modified RomFS")
                }
                LogStream.append("Read $fileCount modified file(s) from ${sourceDoc.name ?: "folder"}")

                if (loc.kind == RomFsSourceKind.NCSD_CCI) {
                    val outFile = File(appContext.cacheDir, "convert_out/${loc.sourceFile.nameWithoutExtension}_repacked.cci")
                    val res = CciRomFsManager.repackCciWithRomFs(
                        originalCci = loc.sourceFile,
                        modifiedRomFsDir = scratchInputDir,
                        outputCci = outFile,
                        scratchDir = scratchWorkDir
                    ) { p, msg ->
                        emitProgress(0.35f + p * 0.65f, msg, "Repacking .cci")
                    }
                    LogStream.append("✓ Repacked .cci (${res.partitionCount} partition(s), ${RomInspector.formatBytes(res.outputSizeBytes)})")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = outFile.name,
                            lastSuccessMessage = "Repacked ${outFile.name} (${RomInspector.formatBytes(res.outputSizeBytes)})"
                        )
                    }
                } else {
                    val outFile = File(appContext.cacheDir, "convert_out/${loc.sourceFile.nameWithoutExtension}_repacked.romfs")
                    val count = RomFsArchive.packDirectory(scratchInputDir, outFile) { p, msg ->
                        emitProgress(0.35f + p * 0.65f, msg, "Repacking RomFS")
                    }
                    LogStream.append("✓ Repacked $count files into ${outFile.name}")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = outFile.name,
                            lastSuccessMessage = "Repacked $count files into ${outFile.name}"
                        )
                    }
                }
            } finally {
                scratchInputDir.deleteRecursively()
            }
        }
    }

    /** Converts game assets in the last extracted RomFS folder; output goes next to it as `<name>_converted`. */
    fun convertExtractedRomFsAssets() {
        val tree = _uiState.value.extractedRomFsTreeUri ?: return
        val sub = _uiState.value.extractedRomFsSubFolder ?: return
        convertAssets(tree, sub, "${sub}_converted")
    }

    /** Converts game assets in a folder the user picked; output goes inside it as `RomBench_converted`. */
    fun convertAssetsInTree(treeUri: Uri) = convertAssets(treeUri, null, CONVERTED_SUBFOLDER)

    private fun convertAssets(parentTreeUri: Uri, subFolder: String?, outputSubFolder: String) {
        runTask("Reading folder to convert...", useForegroundService = true) {
            SafFileHelper.tryTakePersistablePermission(appContext, parentTreeUri)
            val rootDoc = androidx.documentfile.provider.DocumentFile.fromTreeUri(appContext, parentTreeUri)
                ?: error("Cannot access selected folder.")
            val sourceDoc = if (subFolder != null) {
                rootDoc.findFile(subFolder)?.takeIf { it.isDirectory }
                    ?: error("Folder '$subFolder' no longer exists.")
            } else rootDoc
            val scratchIn = File(appContext.cacheDir, "assets_in_${System.nanoTime()}")
            val scratchOut = File(appContext.cacheDir, "assets_out_${System.nanoTime()}")
            try {
                SafFileHelper.copyDocumentTreeToDirectory(appContext, sourceDoc, scratchIn) { p, msg ->
                    emitProgress(p * 0.25f, msg, "Reading files")
                }
                // Never re-convert an earlier output folder.
                File(scratchIn, CONVERTED_SUBFOLDER).deleteRecursively()
                val summary = GameAssetConverter.convertDirectory(scratchIn, scratchOut) { p, msg ->
                    emitProgress(0.25f + p * 0.4f, msg, "Converting assets")
                }
                scratchIn.deleteRecursively()
                val (count, _) = SafFileHelper.copyDirectoryToTreeUri(appContext, scratchOut, parentTreeUri, outputSubFolder) { p, msg ->
                    emitProgress(0.65f + p * 0.35f, msg, "Saving converted files")
                }
                val displayPath = "${SafFileHelper.getTreeDisplayName(appContext, parentTreeUri)}/$outputSubFolder"
                LogStream.append("✓ Converted assets → $displayPath ($count files)")
                summary.describe().lines().forEach { LogStream.append("  $it") }
                _uiState.update {
                    it.copy(
                        convertedAssetsDisplayPath = displayPath,
                        convertedAssetsSummary = summary.describe(),
                        lastSuccessMessage = "Saved $count files to $displayPath"
                    )
                }
            } finally {
                scratchIn.deleteRecursively()
                scratchOut.deleteRecursively()
            }
        }
    }

    /** Deletes RomBench's own scratch copies in the cache folder. User files are never touched. */
    fun clearTemporaryFiles() {
        runTask("Clearing temporary files...") {
            val before = appContext.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            appContext.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            _uiState.update {
                it.copy(
                    romFsFile = null, romFsLocation = null, romFsEntries = emptyList(),
                    pendingOutputFile = null, pendingOutputSuggestedName = null, inspectedFile = null,
                    baseRomFile = null, patchFile = null,
                    lastSuccessMessage = "Freed ${RomInspector.formatBytes(before)}"
                )
            }
        }
    }

    fun selectTextureProfile(profile: EmulatorTextureProfile) {
        _uiState.update { it.copy(selectedTextureProfile = profile) }
        refreshLocalTexturePacks(profile)
    }

    fun refreshLocalTexturePacks(profile: EmulatorTextureProfile = _uiState.value.selectedTextureProfile) {
        viewModelScope.launch(Dispatchers.IO) {
            val root = File(appContext.filesDir, "texture_packs/${profile.name.lowercase()}").apply { mkdirs() }
            val packs = TexturePackManager.scanPacks(root, profile)
            _uiState.update { it.copy(texturePacks = packs) }
        }
    }

    fun importTexturePackZip(uri: Uri, titleId: String) {
        val cleanId = titleId.trim().ifEmpty { "DEFAULT" }
        val profile = _uiState.value.selectedTextureProfile
        runTask("Importing texture pack zip...") {
            val zipFile = SafFileHelper.copyUriToWorkFile(appContext, uri, "tex_zip")
            val targetDir = File(appContext.filesDir, "texture_packs/${profile.name.lowercase()}/$cleanId")
            val count = TexturePackManager.importPackFromZip(zipFile, targetDir)
            val packs = TexturePackManager.scanPacks(targetDir.parentFile!!, profile)
            LogStream.append("Imported $count texture files into ${profile.displayName}/$cleanId")
            _uiState.update {
                it.copy(
                    texturePacks = packs,
                    lastSuccessMessage = "Imported $count texture files for $cleanId"
                )
            }
        }
    }

    fun setBaseRomForPatch(uri: Uri) {
        runTask("Loading base ROM...") {
            val file = SafFileHelper.copyUriToWorkFile(appContext, uri, "patch_base")
            _uiState.update { it.copy(baseRomFile = file, lastSuccessMessage = "Loaded base ROM: ${file.name}") }
        }
    }

    fun setPatchFile(uri: Uri) {
        runTask("Loading patch file...") {
            val file = SafFileHelper.copyUriToWorkFile(appContext, uri, "patch_file")
            _uiState.update { it.copy(patchFile = file, lastSuccessMessage = "Loaded patch: ${file.name}") }
        }
    }

    fun applySelectedPatch() {
        val base = _uiState.value.baseRomFile ?: return
        val patch = _uiState.value.patchFile ?: return
        runTask("Applying patch...") {
            val outDir = File(appContext.cacheDir, "patch_out").apply { mkdirs() }
            val outFile = File(outDir, "${base.nameWithoutExtension}_patched.${base.extension}")
            val head = patch.inputStream().use { val b = ByteArray(4); val n = it.read(b); b.copyOf(maxOf(n, 0)) }
            val kind = when {
                com.rombench.core.patcher.XdeltaPatcher.isXdelta(head) -> "xdelta"
                head.size >= 4 && String(head, Charsets.ISO_8859_1) == "BPS1" -> "bps"
                head.size >= 4 && String(head, 0, 4, Charsets.ISO_8859_1) == "PATC" -> "ips"
                else -> patch.extension.lowercase()
            }
            when (kind) {
                "xdelta", "vcdiff", "delta" -> {
                    val res = com.rombench.core.patcher.XdeltaPatcher.apply(base, patch, outFile) { p ->
                        emitProgress(p, "Applying xdelta patch…", "Applying patch")
                    }
                    val check = if (res.checksummedWindows > 0) " • checksums verified" else ""
                    LogStream.append("✓ Applied xdelta patch ${patch.name} (${res.windows} window(s)$check)")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = outFile.name,
                            lastSuccessMessage = "xdelta patch applied (${RomInspector.formatBytes(outFile.length())}$check)"
                        )
                    }
                }
                "ips" -> {
                    IpsPatcher.applyPatch(base, patch, outFile)
                    LogStream.append("✓ Applied IPS patch ${patch.name}")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = outFile.name,
                            lastSuccessMessage = "IPS patch applied (${RomInspector.formatBytes(outFile.length())})"
                        )
                    }
                }
                "bps" -> {
                    val res = BpsPatcher.applyPatch(base, patch, outFile)
                    LogStream.append("✓ Applied BPS patch ${patch.name} (CRC32=${res.targetCrc32.toString(16).uppercase()})")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = outFile.name,
                            lastSuccessMessage = "BPS patch verified (Target CRC32: ${res.targetCrc32.toString(16).uppercase()})"
                        )
                    }
                }
                else -> error("Unsupported patch type: .${patch.extension}. Supported: .ips, .bps, .xdelta / .vcdiff")
            }
        }
    }

    fun updateLayeredFsTitleId(titleId: String) {
        _uiState.update { it.copy(layeredFsTitleId = titleId) }
        refreshLayeredFsMods(titleId)
    }

    fun refreshLayeredFsMods(titleId: String = _uiState.value.layeredFsTitleId) {
        viewModelScope.launch(Dispatchers.IO) {
            val modsRoot = File(appContext.filesDir, "layeredfs_mods").apply { mkdirs() }
            val mods = LayeredFsManager.listMods(modsRoot, titleId.trim())
            val conflicts = LayeredFsManager.detectConflicts(mods)
            _uiState.update { it.copy(layeredFsMods = mods, modConflicts = conflicts) }
        }
    }

    fun toggleLayeredFsMod(mod: LayeredFsMod) {
        viewModelScope.launch(Dispatchers.IO) {
            LayeredFsManager.toggleMod(mod)
            refreshLayeredFsMods(_uiState.value.layeredFsTitleId)
        }
    }

    private fun emitProgress(fraction: Float, message: String, serviceTitle: String) {
        _uiState.update { it.copy(progress = fraction, statusMessage = message) }
        ConversionForegroundService.updateProgress(
            appContext,
            title = serviceTitle,
            message = message,
            progressPct = (fraction * 100).toInt().coerceIn(0, 100)
        )
    }

    private fun runTask(
        initialMessage: String,
        useForegroundService: Boolean = false,
        block: suspend () -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    progress = 0.05f,
                    statusMessage = initialMessage,
                    lastError = null,
                    lastSuccessMessage = null,
                    spaceWarning = null
                )
            }
            if (useForegroundService) {
                ConversionForegroundService.updateProgress(appContext, "RomBench", initialMessage, 5)
            }
            try {
                block()
                _uiState.update { it.copy(isBusy = false, progress = 1f, statusMessage = "Done") }
            } catch (e: Exception) {
                val err = e.message ?: e::class.java.simpleName
                LogStream.append("ERROR: $err")
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        progress = 0f,
                        statusMessage = "Error",
                        lastError = err
                    )
                }
            } finally {
                if (useForegroundService) {
                    ConversionForegroundService.stop(appContext)
                }
            }
        }
    }
}
