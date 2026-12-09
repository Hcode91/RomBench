package com.rombench.core.textures

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

enum class EmulatorTextureProfile(
    val displayName: String,
    val relativePathHint: String,
    val supportedExtensions: Set<String>
) {
    AZAHAR_CITRA("Azahar / Citra (3DS)", "load/textures/<TitleID>/", setOf("png", "dds", "ktx")),
    DOLPHIN("Dolphin (GameCube / Wii)", "Load/Textures/<GameID>/", setOf("png", "dds")),
    PPSSPP("PPSSPP (PSP)", "PSP/TEXTURES/<GameID>/", setOf("png", "zim", "dds")),
    PCSX2_DUCKSTATION("PCSX2 / DuckStation (PS1 / PS2)", "textures/<Serial>/replacements/", setOf("png", "dds"))
}

data class TexturePackSummary(
    val titleId: String,
    val directory: File,
    val profile: EmulatorTextureProfile,
    val textureFileCount: Int,
    val totalSizeBytes: Long,
    val hasTexturesIni: Boolean
)

object TexturePackManager {

    fun scanPacks(rootDir: File, profile: EmulatorTextureProfile): List<TexturePackSummary> {
        if (!rootDir.exists() || !rootDir.isDirectory) return emptyList()
        val subDirs = rootDir.listFiles { f -> f.isDirectory } ?: return emptyList()

        return subDirs.map { dir ->
            var count = 0
            var totalBytes = 0L
            dir.walkTopDown().forEach { file ->
                if (file.isFile && file.extension.lowercase() in profile.supportedExtensions) {
                    count++
                    totalBytes += file.length()
                }
            }
            TexturePackSummary(
                titleId = dir.name,
                directory = dir,
                profile = profile,
                textureFileCount = count,
                totalSizeBytes = totalBytes,
                hasTexturesIni = File(dir, "textures.ini").exists()
            )
        }.sortedByDescending { it.textureFileCount }
    }

    fun exportPackToZip(packDir: File, outputZip: File): Int {
        require(packDir.exists() && packDir.isDirectory) { "Pack directory not found: ${packDir.absolutePath}" }
        outputZip.parentFile?.mkdirs()
        var fileCount = 0
        ZipOutputStream(FileOutputStream(outputZip)).use { zos ->
            packDir.walkTopDown().filter { it.isFile }.forEach { file ->
                val relPath = file.relativeTo(packDir).path.replace('\\', '/')
                zos.putNextEntry(ZipEntry(relPath))
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
                fileCount++
            }
        }
        return fileCount
    }

    fun importPackFromZip(zipFile: File, targetPackDir: File): Int {
        require(zipFile.exists() && zipFile.isFile) { "Zip archive not found: ${zipFile.absolutePath}" }
        targetPackDir.mkdirs()
        val canonicalTarget = targetPackDir.canonicalFile
        var extracted = 0

        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val dest = File(targetPackDir, entry.name).canonicalFile
                require(dest.path.startsWith(canonicalTarget.path + File.separator)) {
                    "Blocked unsafe zip path traversal entry: ${entry.name}"
                }
                dest.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(dest).use { output -> input.copyTo(output) }
                }
                extracted++
            }
        }
        return extracted
    }
}
