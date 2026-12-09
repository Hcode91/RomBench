package com.rombench.core.converter

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

data class BatchItemResult(
    val entryName: String,
    val outputFile: File?,
    val success: Boolean,
    val message: String
)

data class BatchZipResult(
    val totalMatched: Int,
    val succeeded: Int,
    val failed: Int,
    val items: List<BatchItemResult>
)

/**
 * Lazily extracts supported ROM entries one at a time from a .zip archive,
 * converts each entry, and immediately deletes the temporary extracted file
 * to keep cache pressure low on Android devices.
 */
object BatchZipProcessor {

    fun listMatchingEntries(zipFile: File, allowedExtensions: Set<String>): List<String> {
        val normalized = allowedExtensions.map { it.lowercase() }.toSet()
        val matched = mutableListOf<String>()
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val ext = entry.name.substringAfterLast('.', "").lowercase()
                if (ext in normalized) {
                    matched += entry.name
                }
            }
        }
        return matched.sorted()
    }

    fun processZipLazily(
        zipFile: File,
        outputDir: File,
        scratchDir: File,
        allowedExtensions: Set<String>,
        groupedSubfolder: Boolean = false,
        log: ((String) -> Unit)? = null,
        listener: ProgressListener? = null,
        convertSingle: (extractedFile: File, targetDir: File, entryName: String) -> File
    ): BatchZipResult {
        require(zipFile.exists() && zipFile.isFile) { "Zip archive not found: ${zipFile.absolutePath}" }
        val normalized = allowedExtensions.map { it.lowercase() }.toSet()

        val finalOutDir = if (groupedSubfolder) {
            File(outputDir, zipFile.nameWithoutExtension).apply { mkdirs() }
        } else {
            outputDir.apply { mkdirs() }
        }
        scratchDir.mkdirs()

        val results = mutableListOf<BatchItemResult>()

        ZipFile(zipFile).use { zip ->
            val matchedEntries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .filter { it.name.substringAfterLast('.', "").lowercase() in normalized }
                .toList()

            if (matchedEntries.isEmpty()) {
                log?.invoke("No matching files (${normalized.joinToString(", ")}) found in ${zipFile.name}")
                return BatchZipResult(0, 0, 0, emptyList())
            }

            log?.invoke("Found ${matchedEntries.size} file(s) in ${zipFile.name}")

            matchedEntries.forEachIndexed { idx, entry ->
                val safeName = File(entry.name).name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val tempFile = File(scratchDir, "batch_${idx}_$safeName")

                try {
                    val baseProgress = idx.toFloat() / matchedEntries.size.toFloat()
                    listener?.onProgress(baseProgress, "[${idx + 1}/${matchedEntries.size}] Extracting $safeName...")
                    log?.invoke("[${idx + 1}/${matchedEntries.size}] Extracting $safeName")

                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(tempFile).use { output ->
                            input.copyTo(output, bufferSize = 256 * 1024)
                        }
                    }

                    listener?.onProgress(
                        (idx + 0.5f) / matchedEntries.size.toFloat(),
                        "[${idx + 1}/${matchedEntries.size}] Converting $safeName..."
                    )
                    val outFile = convertSingle(tempFile, finalOutDir, entry.name)
                    log?.invoke("✓ Saved ${outFile.name}")
                    results += BatchItemResult(entry.name, outFile, true, "Saved ${outFile.name}")
                } catch (e: Exception) {
                    val msg = e.message ?: e::class.java.simpleName
                    log?.invoke("✗ Failed $safeName: $msg")
                    results += BatchItemResult(entry.name, null, false, msg)
                } finally {
                    // Immediately free temp storage before moving to the next entry
                    tempFile.delete()
                }
            }
        }

        val succeeded = results.count { it.success }
        val failed = results.size - succeeded
        listener?.onProgress(1.0f, "Batch complete: $succeeded succeeded, $failed failed")
        return BatchZipResult(
            totalMatched = results.size,
            succeeded = succeeded,
            failed = failed,
            items = results
        )
    }
}
