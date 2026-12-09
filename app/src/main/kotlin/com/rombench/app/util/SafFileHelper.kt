package com.rombench.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream

/**
 * Helper for copying Storage Access Framework (SAF) URIs and folder trees into
 * app-private scratch storage for random-access binary processing, and exporting
 * results back to user-accessible folders/URIs.
 */
object SafFileHelper {

    fun getDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "selected_file.bin"
    }

    fun getTreeDisplayName(context: Context, treeUri: Uri): String {
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        return doc?.name ?: treeUri.lastPathSegment?.substringAfterLast(':') ?: "Selected Folder"
    }

    fun tryTakePersistablePermission(context: Context, uri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }
    }

    fun copyUriToWorkFile(context: Context, uri: Uri, subDir: String = "work"): File {
        val name = getDisplayName(context, uri).replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dir = File(context.cacheDir, subDir).apply { mkdirs() }
        val dest = File(dir, name)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output, bufferSize = 256 * 1024)
            }
        } ?: throw IllegalStateException("Unable to open input stream for $uri")
        return dest
    }

    fun copyFileToUri(context: Context, sourceFile: File, targetUri: Uri) {
        context.contentResolver.openOutputStream(targetUri)?.use { output ->
            sourceFile.inputStream().use { input ->
                input.copyTo(output, bufferSize = 256 * 1024)
            }
        } ?: throw IllegalStateException("Unable to open output stream for $targetUri")
    }

    /**
     * Copies all files from [sourceDir] into a subfolder named [subFolderName] inside
     * the user-selected SAF directory [targetTreeUri].
     * Returns `(copiedFileCount, createdSubFolderDocumentFile)`.
     */
    fun copyDirectoryToTreeUri(
        context: Context,
        sourceDir: File,
        targetTreeUri: Uri,
        subFolderName: String,
        onProgress: ((Float, String) -> Unit)? = null
    ): Pair<Int, DocumentFile> {
        val parentDoc = DocumentFile.fromTreeUri(context, targetTreeUri)
            ?: throw IllegalStateException("Cannot access selected destination folder.")

        val safeSub = subFolderName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val rootDoc = parentDoc.findFile(safeSub)?.takeIf { it.isDirectory }
            ?: parentDoc.createDirectory(safeSub)
            ?: throw IllegalStateException("Cannot create folder '$safeSub' in selected destination.")

        val files = sourceDir.walkTopDown().filter { it.isFile }.toList()
        val dirCache = HashMap<String, DocumentFile>()
        dirCache[""] = rootDoc

        // Folders we just created are known to be empty, so we can skip the slow findFile() lookups.
        val freshDirs = HashSet<String>()
        if (rootDoc.listFiles().isEmpty()) freshDirs += ""

        fun getOrCreateDir(relDir: String): DocumentFile {
            dirCache[relDir]?.let { return it }
            val parentRel = relDir.substringBeforeLast('/', "")
            val name = relDir.substringAfterLast('/')
            val parent = getOrCreateDir(parentRel)
            val existing = if (parentRel in freshDirs) null else parent.findFile(name)?.takeIf { it.isDirectory }
            val created = existing ?: parent.createDirectory(name)?.also { freshDirs += relDir }
                ?: throw IllegalStateException("Cannot create subdirectory '$relDir'")
            dirCache[relDir] = created
            return created
        }

        val total = files.size.coerceAtLeast(1)
        var copied = 0
        files.forEachIndexed { idx, file ->
            val relPath = file.relativeTo(sourceDir).path.replace('\\', '/')
            val relDir = if ('/' in relPath) relPath.substringBeforeLast('/') else ""
            val fileName = relPath.substringAfterLast('/')
            val dirDoc = getOrCreateDir(relDir)

            if (relDir !in freshDirs) dirDoc.findFile(fileName)?.delete()
            val outDoc = dirDoc.createFile("application/octet-stream", fileName)
                ?: throw IllegalStateException("Cannot create file '$relPath' in destination folder.")

            context.contentResolver.openOutputStream(outDoc.uri, "w")?.use { output ->
                file.inputStream().use { input ->
                    input.copyTo(output, bufferSize = 256 * 1024)
                }
            } ?: throw IllegalStateException("Unable to write to '$relPath'")

            copied++
            if (idx % 5 == 0 || idx == files.lastIndex) {
                onProgress?.invoke((idx + 1).toFloat() / total.toFloat(), "Exporting $fileName (${idx + 1}/$total)...")
            }
        }
        return copied to rootDoc
    }

    /**
     * Copies all files recursively from a user-selected SAF folder [sourceDoc] into [targetDir].
     */
    fun copyDocumentTreeToDirectory(
        context: Context,
        sourceDoc: DocumentFile,
        targetDir: File,
        onProgress: ((Float, String) -> Unit)? = null
    ): Int {
        if (targetDir.exists()) targetDir.deleteRecursively()
        targetDir.mkdirs()

        val allFiles = mutableListOf<Pair<DocumentFile, String>>()
        fun collect(doc: DocumentFile, prefix: String) {
            for (child in doc.listFiles()) {
                val name = child.name ?: continue
                val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                if (child.isDirectory) {
                    collect(child, rel)
                } else if (child.isFile) {
                    allFiles += child to rel
                }
            }
        }
        collect(sourceDoc, "")
        require(allFiles.isNotEmpty()) { "Selected folder contains no files to repack." }

        val total = allFiles.size
        allFiles.forEachIndexed { idx, (docFile, relPath) ->
            val dest = File(targetDir, relPath)
            dest.parentFile?.mkdirs()
            context.contentResolver.openInputStream(docFile.uri)?.use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output, bufferSize = 256 * 1024)
                }
            } ?: throw IllegalStateException("Unable to read '$relPath' from selected folder.")

            if (idx % 5 == 0 || idx == allFiles.lastIndex) {
                onProgress?.invoke((idx + 1).toFloat() / total.toFloat(), "Reading ${docFile.name} (${idx + 1}/$total)...")
            }
        }
        return allFiles.size
    }
}
