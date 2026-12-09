package com.rombench.app.ui.home

import com.rombench.app.viewmodel.LibraryKind

/** Platforms a Home "Select System" choice can narrow the tools to. */
enum class Platform(
    val label: String,
    /** Matches ConverterCapability.platform; null = no converters for this platform. */
    val converterPlatform: String?,
    val libraryKinds: Set<LibraryKind>
) {
    N3DS("Nintendo 3DS", "Nintendo 3DS", setOf(LibraryKind.MODS_AZAHAR, LibraryKind.MODS_LUMA, LibraryKind.TEX_AZAHAR)),
    PSP("PSP", "PSP", setOf(LibraryKind.TEX_PPSSPP)),
    PS("PS1 / PS2", "PS1 / PS2", setOf(LibraryKind.TEX_PCSX2)),
    GC_WII("GameCube / Wii", "GameCube / Wii", setOf(LibraryKind.TEX_DOLPHIN)),
    SWITCH("Switch", null, setOf(LibraryKind.MODS_ATMOSPHERE))
}

/** Parts of the multi-section tool screens that a Home card can ask for. */
enum class Section { ROMFS, ASSET_CONVERTER, TEXTURE_PACKS, PATCHER, LAYEREDFS }

/**
 * What a tool screen should show. [platform] null = every platform (Tools tab, "Any System");
 * [sections] null = every section that suits the platform.
 */
data class ToolFilter(val platform: Platform?, val sections: Set<Section>?) {

    fun libraryKinds(group: LibraryKind.Group): List<LibraryKind> =
        LibraryKind.entries.filter { it.group == group && (platform == null || it in platform.libraryKinds) }

    fun converterAllowed(capPlatform: String): Boolean =
        platform == null || platform.converterPlatform == capPlatform

    fun shows(section: Section): Boolean {
        if (sections != null && section !in sections) return false
        return when (section) {
            Section.ROMFS, Section.ASSET_CONVERTER -> platform == null || platform == Platform.N3DS
            Section.TEXTURE_PACKS -> libraryKinds(LibraryKind.Group.TEXTURES).isNotEmpty()
            Section.LAYEREDFS -> libraryKinds(LibraryKind.Group.MODS).isNotEmpty()
            Section.PATCHER -> true
        }
    }

    companion object {
        val ALL = ToolFilter(null, null)
    }
}
