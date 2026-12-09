package com.rombench.app.ui.home

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

/** Full-screen tools the app has. Home cards and the Tools tab both open these. */
enum class ToolId(val title: String, val icon: ImageVector, val summary: String) {
    INSPECT("ROM Inspector", Icons.Default.Search, "Identify a ROM or disc image and read its header details."),
    CONVERT("ROM Converter", Icons.Default.Build, "CIA → CCI/3DS (with decryption), CCI trimming, PSP ISO ⇄ CSO, batch .zip."),
    ROMFS("RomFS & Assets", Icons.Default.Unarchive, "Extract and repack 3DS RomFS, convert game files to PNG/WAV/XML, texture packs."),
    BROWSE("File Browser", Icons.Default.FolderOpen, "Look inside game files: view textures, play sounds, read text, hex view."),
    MODS("Mods & Patches", Icons.Default.Extension, "Apply IPS/BPS patches and manage LayeredFS mod folders.")
}

val CardCyan = Color(0xFF22D3EE)
val CardPurple = Color(0xFFA855F7)
val CardGreen = Color(0xFF22C55E)
val CardOrange = Color(0xFFF97316)
val CardYellow = Color(0xFFEAB308)
val CardPink = Color(0xFFEC4899)
val CardBlue = Color(0xFF3B82F6)
val CardTeal = Color(0xFF14B8A6)

/**
 * One tile in "Available Utilities". [tool] null means the utility is planned but not built yet,
 * so the card shows "Coming soon" and does nothing.
 */
data class Utility(
    val title: String,
    val description: String,
    val icon: ImageVector,
    val color: Color,
    val tool: ToolId?,
    /** Converter to preselect when this opens the ROM Converter. */
    val converterId: String? = null
)

data class GameSystem(
    val name: String,
    val tagline: String,
    val icon: ImageVector,
    val utilities: List<Utility>
)

val Systems: List<GameSystem> = listOf(
    GameSystem(
        "Nintendo 3DS", "Asset extraction, ROM conversion and modding", Icons.Default.Gamepad,
        listOf(
            Utility("Asset Extractors", "Extract the RomFS from a decrypted .cci, .3ds, .cxi or .romfs and convert its files.", Icons.Default.Layers, CardCyan, ToolId.ROMFS),
            Utility("Texture Converter", "Turn game textures into PNG (Gamelion .n3ds and sprite atlases today).", Icons.Default.Image, CardPurple, ToolId.ROMFS),
            Utility("Audio Utilities", "Play CWAV sounds (.bcwav, .adpcm) and save them as WAV.", Icons.Default.MusicNote, CardGreen, ToolId.BROWSE),
            Utility("Model Tools", "View and export BCH / CGFX 3D models.", Icons.Default.ViewInAr, CardOrange, null),
            Utility("Archive Unpacker", "Unpack a RomFS to a folder, edit it, repack to a bootable .cci or .romfs.", Icons.Default.Inventory2, CardYellow, ToolId.ROMFS),
            Utility("ROM Tools", "Convert CIA → CCI/3DS (decrypts with your keys) and trim .cci padding.", Icons.Default.Build, CardBlue, ToolId.CONVERT, "cia_to_cci"),
            Utility("Mods & Patches", "Apply IPS/BPS patches; toggle LayeredFS mods by Title ID.", Icons.Default.Extension, CardTeal, ToolId.MODS),
            Utility("Video Tools", "Extract Moflex / BCSTM video and music streams.", Icons.Default.Movie, CardPink, null)
        )
    ),
    GameSystem(
        "PlayStation Portable", "Disc compression and inspection", Icons.Default.VideogameAsset,
        listOf(
            Utility("ROM Tools", "Compress ISO → CSO, or restore CSO → ISO.", Icons.Default.Build, CardBlue, ToolId.CONVERT, "iso_to_cso"),
            Utility("Inspector", "Read CSO compression details and the ISO volume name.", Icons.Default.Search, CardCyan, ToolId.INSPECT),
            Utility("Texture Packs", "Import PPSSPP texture pack .zip files.", Icons.Default.Image, CardPurple, ToolId.ROMFS),
            Utility("Asset Extractors", "Unpack PSP game archives and textures.", Icons.Default.Layers, CardOrange, null)
        )
    ),
    GameSystem(
        "PlayStation 1 / 2", "Disc inspection and patching", Icons.Default.Album,
        listOf(
            Utility("Inspector", "Read CHD headers and ISO volume names.", Icons.Default.Search, CardCyan, ToolId.INSPECT),
            Utility("Patcher", "Apply IPS / BPS patches to disc images.", Icons.Default.Extension, CardTeal, ToolId.MODS),
            Utility("Texture Packs", "Import PCSX2 / DuckStation texture pack .zip files.", Icons.Default.Image, CardPurple, ToolId.ROMFS),
            Utility("CHD Compressor", "Compress ISO / CUE / GDI to CHD.", Icons.Default.Compress, CardBlue, null),
            Utility("Asset Extractors", "TIM textures, VAG / XA audio, STR video.", Icons.Default.Layers, CardOrange, null)
        )
    ),
    GameSystem(
        "GameCube / Wii", "Disc inspection and texture packs", Icons.Default.Album,
        listOf(
            Utility("Inspector", "Identify GameCube / Wii discs, RVZ and WIA images.", Icons.Default.Search, CardCyan, ToolId.INSPECT),
            Utility("Texture Packs", "Import Dolphin texture pack .zip files.", Icons.Default.Image, CardPurple, ToolId.ROMFS),
            Utility("RVZ Compressor", "Compress ISO / GCM / WBFS to RVZ.", Icons.Default.Compress, CardBlue, null),
            Utility("Asset Extractors", "Unpack disc file systems, TPL textures.", Icons.Default.Layers, CardOrange, null)
        )
    ),
    GameSystem(
        "Nintendo Switch", "Package inspection and mods", Icons.Default.SportsEsports,
        listOf(
            Utility("Inspector", "Read NSP file counts and XCI cartridge size.", Icons.Default.Search, CardCyan, ToolId.INSPECT),
            Utility("Mods", "Toggle LayeredFS mods by Title ID.", Icons.Default.Extension, CardTeal, ToolId.MODS),
            Utility("Asset Extractors", "Unpack NCA / RomFS contents.", Icons.Default.Layers, CardOrange, null)
        )
    ),
    GameSystem(
        "Any System", "Tools that work on files from anything", Icons.Default.Apps,
        listOf(
            Utility("File Browser", "Look inside game files: pictures, sounds, text and hex.", Icons.Default.FolderOpen, CardCyan, ToolId.BROWSE),
            Utility("Asset Converter", "Convert a whole folder of game files to PNG / WAV / XML / TXT.", Icons.Default.Transform, CardPurple, ToolId.ROMFS),
            Utility("Patcher", "Apply IPS or BPS patches to any ROM.", Icons.Default.Extension, CardTeal, ToolId.MODS),
            Utility("Inspector", "Identify what kind of ROM or image a file is.", Icons.Default.Search, CardBlue, ToolId.INSPECT)
        )
    )
)
