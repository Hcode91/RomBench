package com.rombench.core.patcher

import java.io.File

enum class LayeredFsPlatform(val displayName: String, val rootHint: String) {
    NINTENDO_3DS_AZAHAR("3DS (Azahar / Citra)", "load/mods/<TitleID>/"),
    NINTENDO_3DS_LUMA("3DS (Luma3DS)", "luma/titles/<TitleID>/"),
    NINTENDO_SWITCH("Switch (Atmosphere / Emulators)", "atmosphere/contents/<TitleID>/")
}

data class LayeredFsMod(
    val name: String,
    val titleId: String,
    val directory: File,
    val enabled: Boolean,
    val fileCount: Int,
    val modifiedFiles: Set<String>
)

data class ModConflict(
    val relativePath: String,
    val modNames: List<String>
)

/**
 * Manages LayeredFS mod folders per Title ID with enable/disable toggling
 * (via `.disabled` folder suffix) and file-level conflict detection.
 */
object LayeredFsManager {
    private const val DISABLED_SUFFIX = ".disabled"

    fun listMods(modsRootDir: File, titleId: String): List<LayeredFsMod> {
        val titleDir = File(modsRootDir, titleId)
        if (!titleDir.exists() || !titleDir.isDirectory) return emptyList()

        val folders = titleDir.listFiles { f -> f.isDirectory } ?: return emptyList()
        return folders.map { dir ->
            val enabled = !dir.name.endsWith(DISABLED_SUFFIX)
            val cleanName = dir.name.removeSuffix(DISABLED_SUFFIX)
            val relFiles = dir.walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(dir).path.replace('\\', '/') }
                .toSet()

            LayeredFsMod(
                name = cleanName,
                titleId = titleId,
                directory = dir,
                enabled = enabled,
                fileCount = relFiles.size,
                modifiedFiles = relFiles
            )
        }.sortedBy { it.name.lowercase() }
    }

    fun toggleMod(mod: LayeredFsMod): LayeredFsMod {
        val parent = mod.directory.parentFile ?: return mod
        val newName = if (mod.enabled) "${mod.name}$DISABLED_SUFFIX" else mod.name
        val target = File(parent, newName)
        val renamed = mod.directory.renameTo(target)
        return if (renamed) {
            mod.copy(directory = target, enabled = !mod.enabled)
        } else {
            mod
        }
    }

    fun detectConflicts(mods: List<LayeredFsMod>): List<ModConflict> {
        val enabledMods = mods.filter { it.enabled }
        val fileToMods = mutableMapOf<String, MutableList<String>>()
        for (mod in enabledMods) {
            for (path in mod.modifiedFiles) {
                fileToMods.getOrPut(path) { mutableListOf() }.add(mod.name)
            }
        }
        return fileToMods
            .filter { (_, owners) -> owners.size > 1 }
            .map { (path, owners) -> ModConflict(path, owners.sorted()) }
            .sortedBy { it.relativePath }
    }
}
