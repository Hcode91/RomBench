package com.rombench.app.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rombench.app.util.SafFileHelper
import com.rombench.core.library.SlotFolders
import com.rombench.core.textures.TexturePackManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A folder inside an emulator's own storage that RomBench manages: LayeredFS mods or texture
 * packs. Every game gets a folder named after its ID; see [SlotFolders] for the naming rules.
 */
enum class LibraryKind(
    val group: Group,
    val label: String,
    val folderHint: String,
    val idLabel: String,
    val markers: Set<String>,
    val needsTitleId: Boolean
) {
    MODS_AZAHAR(Group.MODS, "Azahar / Citra", "Azahar's user folder → load → mods", "Title ID", setOf("romfs", "exefs"), true),
    MODS_LUMA(Group.MODS, "Luma3DS", "SD card → luma → titles", "Title ID", setOf("romfs", "exefs"), true),
    MODS_ATMOSPHERE(Group.MODS, "Atmosphère (Switch)", "SD card → atmosphere → contents", "Title ID", setOf("romfs", "exefs"), true),
    TEX_AZAHAR(Group.TEXTURES, "Azahar / Citra", "Azahar's user folder → load → textures", "Title ID", emptySet(), true),
    TEX_DOLPHIN(Group.TEXTURES, "Dolphin", "Dolphin's user folder → Load → Textures", "Game ID (e.g. GALE01)", emptySet(), false),
    TEX_PPSSPP(Group.TEXTURES, "PPSSPP", "PSP → TEXTURES", "Game ID (e.g. ULUS10041)", emptySet(), false),
    TEX_PCSX2(Group.TEXTURES, "PCSX2 / DuckStation", "PCSX2 or DuckStation → textures", "Serial (e.g. SLUS-20946)", emptySet(), false);

    enum class Group { MODS, TEXTURES }
}

data class LibrarySlot(val slot: SlotFolders.Slot, val documentId: String)

data class LibraryUiState(
    val kind: LibraryKind,
    val rootUri: Uri? = null,
    val rootName: String? = null,
    val slots: List<LibrarySlot> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null
)

class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val ctx: Context get() = getApplication()
    private val prefs = application.getSharedPreferences("library", Context.MODE_PRIVATE)

    private val _mods = MutableStateFlow(initial(LibraryKind.Group.MODS, LibraryKind.MODS_AZAHAR))
    private val _textures = MutableStateFlow(initial(LibraryKind.Group.TEXTURES, LibraryKind.TEX_AZAHAR))
    val mods: StateFlow<LibraryUiState> = _mods.asStateFlow()
    val textures: StateFlow<LibraryUiState> = _textures.asStateFlow()

    init {
        refresh(LibraryKind.Group.MODS)
        refresh(LibraryKind.Group.TEXTURES)
    }

    private fun flow(g: LibraryKind.Group) = if (g == LibraryKind.Group.MODS) _mods else _textures

    private fun initial(g: LibraryKind.Group, default: LibraryKind): LibraryUiState {
        val kind = prefs.getString("kind_${g.name}", null)?.let { n -> runCatching { LibraryKind.valueOf(n) }.getOrNull() } ?: default
        return stateFor(kind)
    }

    private fun stateFor(kind: LibraryKind): LibraryUiState {
        val uri = prefs.getString("root_${kind.name}", null)?.let(Uri::parse)
            ?.takeIf { u -> ctx.contentResolver.persistedUriPermissions.any { it.uri == u && it.isWritePermission } }
        return LibraryUiState(kind, uri, uri?.let { SafFileHelper.getTreeDisplayName(ctx, it) })
    }

    fun selectKind(kind: LibraryKind) {
        prefs.edit().putString("kind_${kind.group.name}", kind.name).apply()
        flow(kind.group).value = stateFor(kind)
        refresh(kind.group)
    }

    fun setRoot(kind: LibraryKind, treeUri: Uri) {
        SafFileHelper.tryTakePersistablePermission(ctx, treeUri)
        prefs.edit().putString("root_${kind.name}", treeUri.toString()).apply()
        flow(kind.group).value = stateFor(kind).copy(rootUri = treeUri, rootName = SafFileHelper.getTreeDisplayName(ctx, treeUri))
        refresh(kind.group)
    }

    fun clearMessages(g: LibraryKind.Group) = flow(g).update { it.copy(message = null, error = null) }

    private fun activeNames(kind: LibraryKind): Map<String, String> =
        prefs.getStringSet("active_${kind.name}", emptySet())!!.mapNotNull {
            val i = it.indexOf('='); if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
        }.toMap()

    private fun setActiveName(kind: LibraryKind, id: String, name: String?) {
        val m = activeNames(kind).toMutableMap()
        if (name == null) m.remove(id) else m[id] = name
        prefs.edit().putStringSet("active_${kind.name}", m.map { "${it.key}=${it.value}" }.toSet()).apply()
    }

    fun refresh(g: LibraryKind.Group) {
        val s = flow(g).value
        val root = s.rootUri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching { listSlots(s.kind, root) }
            flow(g).update { cur ->
                if (cur.kind != s.kind) cur
                else r.fold({ cur.copy(slots = it) }, { e -> cur.copy(slots = emptyList(), error = "Cannot read folder: ${e.message}") })
            }
        }
    }

    private data class Child(val id: String, val name: String, val isDir: Boolean)

    private fun children(treeUri: Uri, parentDocId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val out = ArrayList<Child>()
        ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Child(c.getString(0) ?: continue, c.getString(1) ?: continue, c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR)
            }
        }
        return out
    }

    private fun listSlots(kind: LibraryKind, root: Uri): List<LibrarySlot> {
        val names = activeNames(kind)
        return children(root, DocumentsContract.getTreeDocumentId(root))
            .filter { it.isDir }
            .mapNotNull { c -> SlotFolders.parse(c.name, names)?.let { LibrarySlot(it, c.id) } }
            .filter { !kind.needsTitleId || SlotFolders.isTitleId(it.slot.id) }
            .sortedWith(compareBy({ it.slot.id.lowercase() }, { !it.slot.active }, { it.slot.name.lowercase() }))
    }

    /** Counts files in a slot (capped) and whether it has the expected romfs/exefs folders. */
    suspend fun details(kind: LibraryKind, root: Uri, s: LibrarySlot): Pair<Int, Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            var count = 0
            val top = children(root, s.documentId)
            val hasMarker = kind.markers.isEmpty() || top.any { it.isDir && it.name.lowercase() in kind.markers } ||
                top.any { !it.isDir && it.name.lowercase() in setOf("code.ips", "code.bin", "exheader.bin") }
            val stack = ArrayDeque(top)
            while (stack.isNotEmpty() && count < 20000) {
                val c = stack.removeLast()
                if (c.isDir) stack.addAll(children(root, c.id)) else count++
            }
            count to hasMarker
        }.getOrDefault(-1 to true)
    }

    private fun rename(root: Uri, slots: List<LibrarySlot>, plan: List<SlotFolders.Rename>) {
        for (r in plan) {
            val s = slots.firstOrNull { it.slot.folderName == r.from } ?: error("Folder ${r.from} disappeared")
            val doc = DocumentsContract.buildDocumentUriUsingTree(root, s.documentId)
            DocumentsContract.renameDocument(ctx.contentResolver, doc, r.to)
                ?: error("Could not rename ${r.from}")
        }
    }

    fun toggle(g: LibraryKind.Group, target: LibrarySlot) {
        val s = flow(g).value
        val root = s.rootUri ?: return
        flow(g).update { it.copy(busy = true, error = null, message = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching {
                val slots = listSlots(s.kind, root)
                val fresh = slots.firstOrNull { it.slot.folderName == target.slot.folderName } ?: error("Folder no longer exists")
                if (fresh.slot.active) {
                    rename(root, slots, SlotFolders.planDisable(slots.map { it.slot }, fresh.slot))
                    setActiveName(s.kind, fresh.slot.id, null)
                    "Turned off ${fresh.slot.name} for ${fresh.slot.id}"
                } else {
                    rename(root, slots, SlotFolders.planEnable(slots.map { it.slot }, fresh.slot))
                    setActiveName(s.kind, fresh.slot.id, fresh.slot.name)
                    "Turned on ${fresh.slot.name} for ${fresh.slot.id}"
                }
            }
            flow(g).update { cur -> r.fold({ cur.copy(busy = false, message = it) }, { e -> cur.copy(busy = false, error = e.message ?: "Rename failed") }) }
            refresh(g)
        }
    }

    /** Unpacks [zipUri] into a new folder for [id] and turns it on. */
    fun installZip(g: LibraryKind.Group, zipUri: Uri, id: String, name: String) {
        val s = flow(g).value
        val root = s.rootUri ?: return
        val cleanId = SlotFolders.cleanId(id)
        flow(g).update { it.copy(busy = true, error = null, message = "Installing…") }
        viewModelScope.launch(Dispatchers.IO) {
            val work = File(ctx.cacheDir, "library_install_${System.nanoTime()}")
            val r = runCatching {
                require(cleanId.isNotEmpty()) { "Enter a ${s.kind.idLabel}" }
                if (s.kind.needsTitleId) require(SlotFolders.isTitleId(cleanId)) { "Title ID must be 16 hex characters (e.g. 0004000000055D00)" }
                val zip = SafFileHelper.copyUriToWorkFile(ctx, zipUri, "library_zip")
                val unpacked = File(work, "unpacked")
                val count = try { TexturePackManager.importPackFromZip(zip, unpacked) } finally { zip.delete() }
                require(count > 0) { "The zip has no files" }
                val content = SlotFolders.contentRoot(unpacked, s.kind.markers)
                val before = listSlots(s.kind, root)
                val folderName = SlotFolders.disabledName(cleanId, name, before.map { it.slot.folderName }.toSet())
                SafFileHelper.copyDirectoryToTreeUri(ctx, content, root, folderName) { p, msg ->
                    flow(g).update { it.copy(message = "Copying ${(p * 100).toInt()}% • $msg") }
                }
                val slots = listSlots(s.kind, root)
                val added = slots.firstOrNull { it.slot.folderName == folderName } ?: error("Installed folder not found")
                rename(root, slots, SlotFolders.planEnable(slots.map { it.slot }, added.slot))
                setActiveName(s.kind, cleanId, added.slot.name)
                "Installed and turned on ${added.slot.name} for $cleanId ($count files)"
            }
            work.deleteRecursively()
            flow(g).update { cur -> r.fold({ cur.copy(busy = false, message = it) }, { e -> cur.copy(busy = false, message = null, error = e.message ?: "Install failed") }) }
            refresh(g)
        }
    }
}
