package com.rombench.app.viewmodel

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rombench.app.util.SafFileHelper
import com.rombench.core.assets.AssetPreviewer
import com.rombench.core.assets.GamelionN3dsImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One entry in a SAF folder listing. */
data class BrowseEntry(
    val name: String,
    val documentId: String,
    val uri: Uri,
    val isDirectory: Boolean,
    val size: Long
)

/** What the viewer shows for the opened file, already turned into Android objects. */
sealed class OpenedFile(val name: String, val info: String, val uri: Uri) {
    class Image(name: String, info: String, uri: Uri, val bitmap: Bitmap, val pngBytes: (() -> ByteArray)?) : OpenedFile(name, info, uri)
    class Sprites(name: String, info: String, uri: Uri, val sprites: List<Pair<String, Bitmap>>) : OpenedFile(name, info, uri)
    class Audio(name: String, info: String, uri: Uri, val file: File, val exportName: String) : OpenedFile(name, info, uri)
    class Text(name: String, info: String, uri: Uri, val text: String, val truncated: Boolean) : OpenedFile(name, info, uri)
    class Hex(name: String, info: String, uri: Uri, val dump: String) : OpenedFile(name, info, uri)
}

data class BrowserUiState(
    val rootUri: Uri? = null,
    val rootName: String? = null,
    /** Path of (documentId, displayName) from the root to the current folder. */
    val path: List<Pair<String, String>> = emptyList(),
    val entries: List<BrowseEntry> = emptyList(),
    val loading: Boolean = false,
    val opened: OpenedFile? = null,
    val openingName: String? = null,
    val error: String? = null,
    val filter: String = ""
)

class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val ctx: Context get() = getApplication()
    private val prefs = application.getSharedPreferences("browser", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(BrowserUiState())
    val state: StateFlow<BrowserUiState> = _state.asStateFlow()

    private val thumbCache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private var openJob: Job? = null

    init {
        prefs.getString("root", null)?.let { saved ->
            val uri = Uri.parse(saved)
            val stillGranted = ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
            if (stillGranted) setRoot(uri, remember = false)
        }
    }

    fun setRoot(treeUri: Uri, remember: Boolean = true) {
        SafFileHelper.tryTakePersistablePermission(ctx, treeUri)
        if (remember) prefs.edit().putString("root", treeUri.toString()).apply()
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val name = SafFileHelper.getTreeDisplayName(ctx, treeUri)
        _state.update { BrowserUiState(rootUri = treeUri, rootName = name, path = listOf(rootId to name)) }
        reload()
    }

    fun openFolder(entry: BrowseEntry) {
        _state.update { it.copy(path = it.path + (entry.documentId to entry.name), filter = "") }
        reload()
    }

    /** Returns false when already at the root (so the screen can let Back leave the tab). */
    fun goUp(): Boolean {
        val s = _state.value
        if (s.opened != null || s.openingName != null) { closeFile(); return true }
        if (s.path.size <= 1) return false
        _state.update { it.copy(path = it.path.dropLast(1), filter = "") }
        reload()
        return true
    }

    fun jumpTo(depth: Int) {
        val s = _state.value
        if (depth < 0 || depth >= s.path.size) return
        _state.update { it.copy(path = it.path.take(depth + 1), opened = null, filter = "") }
        reload()
    }

    fun setFilter(f: String) = _state.update { it.copy(filter = f) }

    fun closeFile() {
        openJob?.cancel()
        _state.update { it.copy(opened = null, openingName = null) }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    private fun reload() {
        val s = _state.value
        val root = s.rootUri ?: return
        val folderId = s.path.lastOrNull()?.first ?: return
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { listChildren(root, folderId) }
            _state.update {
                if (it.path.lastOrNull()?.first != folderId) it // user navigated away meanwhile
                else result.fold(
                    { list -> it.copy(entries = list, loading = false) },
                    { e -> it.copy(entries = emptyList(), loading = false, error = e.message ?: "Cannot list folder") }
                )
            }
        }
    }

    private fun listChildren(treeUri: Uri, parentId: String): List<BrowseEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val out = ArrayList<BrowseEntry>()
        ctx.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                val size = if (c.isNull(3)) 0L else c.getLong(3)
                out += BrowseEntry(name, id, DocumentsContract.buildDocumentUriUsingTree(treeUri, id), isDir, size)
            }
        }
        return out.sortedWith(compareBy<BrowseEntry>({ !it.isDirectory }, { it.name.lowercase() }))
    }

    private fun readBytes(uri: Uri, limit: Long = 160L * 1024 * 1024): ByteArray =
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val buf = java.io.ByteArrayOutputStream()
            val tmp = ByteArray(256 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(tmp); if (n < 0) break
                total += n
                require(total <= limit) { "File is too large to preview" }
                buf.write(tmp, 0, n)
            }
            buf.toByteArray()
        } ?: error("Cannot open file")

    private fun readHead(uri: Uri, n: Int): ByteArray =
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val b = ByteArray(n); var got = 0
            while (got < n) { val r = input.read(b, got, n - got); if (r < 0) break; got += r }
            b.copyOf(got)
        } ?: ByteArray(0)

    /** Looks up a file beside the current folder's files by name (used for atlas textures). */
    private fun siblingBytes(name: String): ByteArray? =
        _state.value.entries.firstOrNull { !it.isDirectory && it.name.equals(name, ignoreCase = true) }
            ?.let { runCatching { readBytes(it.uri) }.getOrNull() }

    fun open(entry: BrowseEntry) {
        openJob?.cancel()
        _state.update { it.copy(openingName = entry.name, opened = null) }
        openJob = viewModelScope.launch(Dispatchers.IO) {
            val opened = runCatching { buildOpened(entry) }
            _state.update { st ->
                if (st.openingName != entry.name) st
                else opened.fold(
                    { st.copy(opened = it, openingName = null) },
                    { e -> st.copy(openingName = null, error = "${entry.name}: ${e.message ?: e.javaClass.simpleName}") }
                )
            }
        }
    }

    private fun buildOpened(entry: BrowseEntry): OpenedFile {
        val bytes = readBytes(entry.uri)
        val stem = entry.name.substringBeforeLast('.')
        return when (val p = AssetPreviewer.preview(entry.name, bytes, ::siblingBytes)) {
            is AssetPreviewer.Preview.Image -> {
                val bmp = Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888)
                OpenedFile.Image(entry.name, p.info, entry.uri, bmp) {
                    com.rombench.core.assets.PngWriter.encodeArgb(p.argb, p.width, p.height)
                }
            }
            is AssetPreviewer.Preview.PlatformImage -> {
                val bmp = BitmapFactory.decodeByteArray(p.bytes, 0, p.bytes.size) ?: error("Image could not be decoded")
                OpenedFile.Image(entry.name, "${p.info} • ${bmp.width}×${bmp.height}", entry.uri, bmp, null)
            }
            is AssetPreviewer.Preview.Sprites -> OpenedFile.Sprites(entry.name, p.info, entry.uri,
                p.sprites.map { it.name to Bitmap.createBitmap(it.argb, it.width, it.height, Bitmap.Config.ARGB_8888) })
            is AssetPreviewer.Preview.Audio -> {
                val f = File(ctx.cacheDir, "preview_audio.wav").apply { writeBytes(p.wav) }
                OpenedFile.Audio(entry.name, p.info, entry.uri, f, "$stem.wav")
            }
            is AssetPreviewer.Preview.PlatformAudio -> {
                val f = File(ctx.cacheDir, "preview_audio.${p.extension}").apply { writeBytes(p.bytes) }
                OpenedFile.Audio(entry.name, p.info, entry.uri, f, entry.name)
            }
            is AssetPreviewer.Preview.Text -> OpenedFile.Text(entry.name, p.info, entry.uri, p.text, p.truncated)
            is AssetPreviewer.Preview.Hex -> OpenedFile.Hex(entry.name, p.info, entry.uri, p.dump)
        }
    }

    /** Small thumbnail for image-like files; null for everything else. Cached. */
    suspend fun thumbnail(entry: BrowseEntry, maxSide: Int = 96): Bitmap? = withContext(Dispatchers.IO) {
        val key = entry.uri.toString()
        thumbCache.get(key)?.let { return@withContext it }
        val ext = entry.name.substringAfterLast('.', "").lowercase()
        if (entry.isDirectory || entry.size > 32L * 1024 * 1024) return@withContext null
        val bmp = runCatching {
            when {
                ext in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif") -> {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    val bytes = readBytes(entry.uri)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    var sample = 1
                    while (opts.outWidth / (sample * 2) >= maxSide && opts.outHeight / (sample * 2) >= maxSide) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                }
                GamelionN3dsImage.isN3ds(readHead(entry.uri, 0x20)) -> {
                    val img = GamelionN3dsImage.decode(readBytes(entry.uri))
                    Bitmap.createBitmap(img.cropArgb(), img.width, img.height, Bitmap.Config.ARGB_8888)
                }
                else -> null
            }
        }.getOrNull() ?: return@withContext null
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        val thumb = if (scale < 1f) Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * scale).toInt()), maxOf(1, (bmp.height * scale).toInt()), false) else bmp
        thumbCache.put(key, thumb)
        thumb
    }

    suspend fun category(entry: BrowseEntry): AssetPreviewer.Category = withContext(Dispatchers.IO) {
        if (entry.isDirectory) AssetPreviewer.Category.OTHER
        else AssetPreviewer.categorize(entry.name, runCatching { readHead(entry.uri, 0x40) }.getOrDefault(ByteArray(0)))
    }

    /** Saves the opened file in a viewable format to a user-chosen document. */
    fun exportOpened(target: Uri) {
        val o = _state.value.opened ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching {
                ctx.contentResolver.openOutputStream(target)?.use { out ->
                    when (o) {
                        is OpenedFile.Image -> {
                            val png = o.pngBytes?.invoke()
                            if (png != null) out.write(png) else o.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                        is OpenedFile.Audio -> o.file.inputStream().use { it.copyTo(out) }
                        is OpenedFile.Text -> out.write(o.text.toByteArray())
                        is OpenedFile.Hex -> out.write(o.dump.toByteArray())
                        is OpenedFile.Sprites -> error("Use Convert to save all sprites")
                    }
                } ?: error("Cannot write file")
            }
            r.exceptionOrNull()?.let { e -> _state.update { it.copy(error = e.message) } }
        }
    }

    fun suggestedExportName(): String? = when (val o = _state.value.opened) {
        is OpenedFile.Image -> o.name.substringBeforeLast('.') + ".png"
        is OpenedFile.Audio -> o.exportName
        is OpenedFile.Text -> when {
            o.name.endsWith(".xml.bin", true) -> o.name.dropLast(4)
            o.name.substringAfterLast('.', "").lowercase() in setOf("txt", "xml", "json") -> o.name
            else -> "${o.name}.txt"
        }
        is OpenedFile.Hex -> o.name + ".hex.txt"
        else -> null
    }
}
