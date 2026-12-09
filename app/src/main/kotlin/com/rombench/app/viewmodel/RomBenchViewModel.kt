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
import com.rombench.core.inspector.OutputFormat3ds
import com.rombench.core.inspector.RomInfo
import com.rombench.core.inspector.RomInspector
import com.rombench.core.inspector.TitleType3ds
import com.rombench.core.patcher.BpsPatcher
import com.rombench.core.patcher.IpsPatcher
import com.rombench.core.patcher.LayeredFsManager
import com.rombench.core.patcher.LayeredFsMod
import com.rombench.core.patcher.ModConflict
import com.rombench.core.textures.EmulatorTextureProfile
import com.rombench.core.textures.RomFsArchive
import com.rombench.core.textures.RomFsEntry
import com.rombench.core.textures.TexturePackManager
import com.rombench.core.textures.TexturePackSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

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

    // Converter & cia3ds-android workflow
    val capabilities: List<ConverterCapability> = NativeToolRegistry.listCapabilities(),
    val selectedConverterId: String = "cia_to_cci",
    val selectedOutputFormat3ds: OutputFormat3ds = OutputFormat3ds.CCI,
    val batchGroupedSubfolder: Boolean = true,
    val cia3dsNativeAvailable: Boolean = Cia3dsBridge.isNativeAvailable,
    val hasUserSeedDb: Boolean = false,
    val pendingOutputFile: File? = null,
    val pendingOutputSuggestedName: String? = null,
    val lastBatchOutputDir: File? = null,

    // Textures & RomFS
    val romFsFile: File? = null,
    val romFsEntries: List<RomFsEntry> = emptyList(),
    val extractedRomFsDir: File? = null,
    val selectedTextureProfile: EmulatorTextureProfile = EmulatorTextureProfile.AZAHAR_CITRA,
    val texturePacks: List<TexturePackSummary> = emptyList(),

    // Patcher & LayeredFS
    val baseRomFile: File? = null,
    val patchFile: File? = null,
    val layeredFsTitleId: String = "0004000000000000",
    val layeredFsMods: List<LayeredFsMod> = emptyList(),
    val modConflicts: List<ModConflict> = emptyList()
)

class RomBenchViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(
        RomBenchUiState(hasUserSeedDb = Cia3dsBridge.hasUserSeedDb(application))
    )
    val uiState: StateFlow<RomBenchUiState> = _uiState.asStateFlow()

    val logLines: StateFlow<List<String>> = LogStream.lines

    private val appContext get() = getApplication<Application>()

    init {
        Cia3dsBridge.registerWithCoreRegistry()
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
            val titleType = TitleType3ds.fromTitleId(info.titleId)
            LogStream.append("Inspected ${info.fileName}: ${info.platform.displayName} (${info.format.label}), TitleType=${titleType.displayName}")
            _uiState.update {
                it.copy(
                    inspectedRom = info,
                    inspectedFile = file,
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

    fun importSeedDb(uri: Uri) {
        runTask("Importing seeddb.bin...") {
            val temp = SafFileHelper.copyUriToWorkFile(appContext, uri, "keys_tmp")
            val dest = Cia3dsBridge.getUserSeedDbFile(appContext)
            dest.parentFile?.mkdirs()
            temp.copyTo(dest, overwrite = true)
            temp.delete()
            LogStream.append("Imported user seeddb.bin (${RomInspector.formatBytes(dest.length())})")
            _uiState.update {
                it.copy(
                    hasUserSeedDb = true,
                    lastSuccessMessage = "Imported seeddb.bin (${RomInspector.formatBytes(dest.length())})"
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
                    val targetExt = if (outFormat3ds == OutputFormat3ds.THREE_DS) "3ds" else "cci"
                    val outFile = File(outDir, "$baseName.$targetExt")
                    val res = CiaToCciConverter.convert(inputFile, outFile) { p, msg ->
                        emitProgress(p, msg, "Converting ${inputFile.name}")
                    }
                    LogStream.append("✓ Converted ${res.titleId} (${res.partitionCount} partition(s), ${RomInspector.formatBytes(res.outputSizeBytes)})")
                    _uiState.update {
                        it.copy(
                            pendingOutputFile = outFile,
                            pendingOutputSuggestedName = "$baseName.$targetExt",
                            lastSuccessMessage = "Converted ${res.titleId} (${res.partitionCount} partition(s), ${RomInspector.formatBytes(res.outputSizeBytes)})"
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
    fun runBatchZipConversion(zipUri: Uri) {
        val converterId = _uiState.value.selectedConverterId
        val grouped = _uiState.value.batchGroupedSubfolder
        val outExt3ds = if (_uiState.value.selectedOutputFormat3ds == OutputFormat3ds.THREE_DS) "3ds" else "cci"

        runTask("Scanning .zip archive...", useForegroundService = true) {
            val zipFile = SafFileHelper.copyUriToWorkFile(appContext, zipUri, "batch_zip")
            val outRoot = File(appContext.filesDir, "batch_outputs").apply { mkdirs() }
            val scratch = File(appContext.cacheDir, "batch_scratch").apply { mkdirs() }

            val allowedExts = when (converterId) {
                "cia_to_cci" -> setOf("cia")
                "cci_trim" -> setOf("cci", "3ds")
                "iso_to_cso" -> setOf("iso")
                "cso_to_iso" -> setOf("cso")
                else -> setOf("cia", "3ds", "cci", "iso", "cso")
            }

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
                        CiaToCciConverter.convert(extracted, dst)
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

            val singleOut = batchResult.items.singleOrNull { it.success }?.outputFile
            _uiState.update {
                it.copy(
                    lastBatchOutputDir = outRoot,
                    pendingOutputFile = singleOut ?: it.pendingOutputFile,
                    pendingOutputSuggestedName = singleOut?.name ?: it.pendingOutputSuggestedName,
                    lastSuccessMessage = "Batch complete: ${batchResult.succeeded}/${batchResult.totalMatched} converted (${batchResult.failed} failed)"
                )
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
        runTask("Reading RomFS archive...") {
            val file = SafFileHelper.copyUriToWorkFile(appContext, uri, "romfs")
            val entries = RomFsArchive.listEntries(file)
            LogStream.append("Loaded RomFS ${file.name} (${entries.size} entries)")
            _uiState.update {
                it.copy(
                    romFsFile = file,
                    romFsEntries = entries,
                    lastSuccessMessage = "Loaded RomFS with ${entries.size} files"
                )
            }
        }
    }

    fun extractCurrentRomFs() {
        val romFs = _uiState.value.romFsFile ?: return
        runTask("Extracting RomFS...", useForegroundService = true) {
            val extractDir = File(appContext.filesDir, "extracted_romfs/${romFs.nameWithoutExtension}")
            val count = RomFsArchive.extractAll(romFs, extractDir) { p, msg ->
                emitProgress(p, msg, "Extracting RomFS")
            }
            LogStream.append("Extracted $count files to ${extractDir.name}")
            _uiState.update {
                it.copy(
                    extractedRomFsDir = extractDir,
                    lastSuccessMessage = "Extracted $count files to ${extractDir.name}"
                )
            }
        }
    }

    fun repackExtractedRomFs() {
        val srcDir = _uiState.value.extractedRomFsDir ?: return
        runTask("Repacking RomFS...", useForegroundService = true) {
            val outFile = File(appContext.cacheDir, "convert_out/${srcDir.name}_repacked.romfs")
            val count = RomFsArchive.packDirectory(srcDir, outFile) { p, msg ->
                emitProgress(p, msg, "Repacking RomFS")
            }
            LogStream.append("Repacked $count files into ${outFile.name}")
            _uiState.update {
                it.copy(
                    pendingOutputFile = outFile,
                    pendingOutputSuggestedName = outFile.name,
                    lastSuccessMessage = "Repacked $count files into ${outFile.name}"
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
            when (patch.extension.lowercase()) {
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
                else -> error("Unsupported patch extension: .${patch.extension}. Supported: .ips, .bps")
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
