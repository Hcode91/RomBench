package com.rombench.core.library

import java.io.File

/**
 * Naming rules for mod / texture-pack folders that live inside an emulator's own folder
 * (e.g. Azahar `load/mods`, Dolphin `Load/Textures`).
 *
 * Emulators only load a folder named exactly after the game's ID, so:
 *  - active:   `<ID>`
 *  - inactive: `<ID>.<Name>.disabled` (or plain `<ID>.disabled`)
 * Several inactive variants can sit next to one active one; enabling a variant renames the
 * current active folder out of the way first. Emulators ignore the renamed folders.
 */
object SlotFolders {

    const val DISABLED = ".disabled"

    data class Slot(val folderName: String, val id: String, val name: String, val active: Boolean)
    data class Rename(val from: String, val to: String)

    private val TITLE_ID = Regex("^[0-9A-Fa-f]{16}$")

    fun isTitleId(s: String) = TITLE_ID.matches(s)

    /** Parses a folder name; null for things that are not ours (hidden folders, empty names). */
    fun parse(folderName: String, activeNames: Map<String, String> = emptyMap()): Slot? {
        if (folderName.isBlank() || folderName.startsWith(".")) return null
        return if (folderName.endsWith(DISABLED, ignoreCase = true)) {
            val base = folderName.dropLast(DISABLED.length)
            val id = base.substringBefore('.')
            if (id.isBlank()) return null
            val name = base.substringAfter('.', "").ifBlank { "Disabled" }
            Slot(folderName, id, name, false)
        } else {
            Slot(folderName, folderName, activeNames[folderName] ?: "Active", true)
        }
    }

    fun cleanName(name: String): String =
        name.trim().replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(40).ifBlank { "Mod" }

    fun cleanId(id: String): String = id.trim().replace(Regex("[^A-Za-z0-9_-]"), "")

    /** A free `<ID>.<Name>.disabled` name, adding "_2", "_3"… if needed. */
    fun disabledName(id: String, name: String, existing: Set<String>): String {
        val base = cleanName(name)
        var candidate = "$id.$base$DISABLED"
        var n = 2
        val lower = existing.map { it.lowercase() }.toSet()
        while (candidate.lowercase() in lower) candidate = "$id.${base}_$n$DISABLED".also { n++ }
        return candidate
    }

    /** Renames needed to make [target] the active folder for its ID. */
    fun planEnable(slots: List<Slot>, target: Slot): List<Rename> {
        if (target.active) return emptyList()
        val existing = slots.map { it.folderName }.toMutableSet()
        val out = ArrayList<Rename>()
        slots.firstOrNull { it.active && it.id.equals(target.id, ignoreCase = true) }?.let { cur ->
            val to = disabledName(cur.id, cur.name, existing)
            out += Rename(cur.folderName, to)
            existing -= cur.folderName; existing += to
        }
        out += Rename(target.folderName, target.id)
        return out
    }

    fun planDisable(slots: List<Slot>, target: Slot): List<Rename> {
        if (!target.active) return emptyList()
        return listOf(Rename(target.folderName, disabledName(target.id, target.name, slots.map { it.folderName }.toSet())))
    }

    /**
     * Finds the folder inside an unpacked zip that should become the slot's contents.
     * If any folder holds one of [markers] (e.g. `romfs`, `exefs`), that folder is used.
     * Otherwise single wrapper folders are stripped (a zip of `GALE01/…` installs its contents).
     */
    fun contentRoot(unpacked: File, markers: Set<String>): File {
        if (markers.isNotEmpty()) {
            val hit = unpacked.walkTopDown().maxDepth(4)
                .filter { it.isDirectory && it.name.lowercase() in markers }
                .minByOrNull { it.path.count { c -> c == File.separatorChar } }
            if (hit != null) return hit.parentFile ?: unpacked
        }
        var dir = unpacked
        while (true) {
            val kids = dir.listFiles()?.filterNot { it.name.startsWith(".") || it.name == "__MACOSX" } ?: return dir
            if (kids.size == 1 && kids[0].isDirectory) dir = kids[0] else return dir
        }
    }
}
