package com.rombench.core.converter

import java.io.File

fun interface ProgressListener {
    fun onProgress(fraction: Float, statusMessage: String)
}

enum class ToolBackend {
    BUILT_IN_KOTLIN,
    NATIVE_NDK
}

data class ConverterCapability(
    val id: String,
    val name: String,
    val inputExtensions: List<String>,
    val outputExtension: String,
    val platform: String,
    val backend: ToolBackend,
    val isAvailable: Boolean,
    val description: String
)

/**
 * Abstraction for optional C++/Rust NDK native libraries (e.g., libchdman, libdolphin_tool, libxdelta3).
 * Built-in pure Kotlin converters work out-of-the-box on all Android ABIs without external binaries.
 */
interface NativeToolBridge {
    val toolId: String
    fun isLibraryLoaded(): Boolean
    fun execute(inputFile: File, outputFile: File, options: Map<String, String>, listener: ProgressListener?)
}

object NativeToolRegistry {
    private val registeredBridges = mutableMapOf<String, NativeToolBridge>()

    fun register(bridge: NativeToolBridge) {
        registeredBridges[bridge.toolId] = bridge
    }

    fun get(toolId: String): NativeToolBridge? = registeredBridges[toolId]

    fun listCapabilities(): List<ConverterCapability> = listOf(
        ConverterCapability(
            id = "cia_to_cci",
            name = "3DS .cia → .cci (.3ds)",
            inputExtensions = listOf("cia"),
            outputExtension = "cci",
            platform = "Nintendo 3DS",
            backend = ToolBackend.BUILT_IN_KOTLIN,
            isAvailable = true,
            description = "Repacks decrypted 3DS CIA title contents into a bootable NCSD cartridge image (.cci) for Azahar / Citra."
        ),
        ConverterCapability(
            id = "cci_trim",
            name = "3DS .cci / .3ds Trimmer",
            inputExtensions = listOf("cci", "3ds"),
            outputExtension = "cci",
            platform = "Nintendo 3DS",
            backend = ToolBackend.BUILT_IN_KOTLIN,
            isAvailable = true,
            description = "Removes unused 0xFF cartridge padding from NCSD images while keeping all partitions intact."
        ),
        ConverterCapability(
            id = "iso_to_cso",
            name = "PSP .iso → .cso Compressor",
            inputExtensions = listOf("iso"),
            outputExtension = "cso",
            platform = "PSP",
            backend = ToolBackend.BUILT_IN_KOTLIN,
            isAvailable = true,
            description = "Compresses PSP ISO-9660 disc images into CISO v1 (.cso) using raw Deflate blocks."
        ),
        ConverterCapability(
            id = "cso_to_iso",
            name = "PSP .cso → .iso Decompressor",
            inputExtensions = listOf("cso"),
            outputExtension = "iso",
            platform = "PSP",
            backend = ToolBackend.BUILT_IN_KOTLIN,
            isAvailable = true,
            description = "Restores CISO v1 (.cso) archives back to standard uncompressed .iso images."
        ),
        ConverterCapability(
            id = "iso_to_chd",
            name = "PS1/PS2 .iso/.cue → .chd",
            inputExtensions = listOf("iso", "cue", "gdi"),
            outputExtension = "chd",
            platform = "PS1 / PS2",
            backend = ToolBackend.NATIVE_NDK,
            isAvailable = registeredBridges["chdman"]?.isLibraryLoaded() == true,
            description = "Requires optional libchdman NDK plugin for LZMA/FLAC/Zstd hunk encoding."
        ),
        ConverterCapability(
            id = "iso_to_rvz",
            name = "GameCube/Wii .iso → .rvz",
            inputExtensions = listOf("iso", "gcm", "wbfs"),
            outputExtension = "rvz",
            platform = "GameCube / Wii",
            backend = ToolBackend.NATIVE_NDK,
            isAvailable = registeredBridges["dolphin_tool"]?.isLibraryLoaded() == true,
            description = "Requires optional libdolphin_tool NDK plugin for RVZ lossless disc compression."
        )
    )
}
