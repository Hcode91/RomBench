package com.rombench.core.inspector

enum class TitleType3ds(
    val displayName: String,
    val supportsCciOutput: Boolean
) {
    GAME("Game / Application", true),
    DEMO("Demo", true),
    UPDATE("Game Update / Patch", false),
    DLC("Downloadable Content (DLC)", false),
    DSIWARE("DSiWare", false),
    SYSTEM("System Title / Applet", false),
    UNKNOWN("Unknown 3DS Title", true);

    companion object {
        /**
         * Classifies a 16-hex-character Nintendo 3DS Title ID (e.g. "0004000000123400")
         * based on its high 32-bit category prefix.
         */
        fun fromTitleId(titleIdHex: String?): TitleType3ds {
            if (titleIdHex == null || titleIdHex.length < 8) return UNKNOWN
            return when (titleIdHex.substring(0, 8).uppercase()) {
                "00040000" -> GAME
                "00040002" -> DEMO
                "0004000E" -> UPDATE
                "0004008C" -> DLC
                "00048004", "00048005", "0004800F" -> DSIWARE
                "00040010", "0004001B", "00040030", "0004009B", "00040130", "00040138" -> SYSTEM
                else -> UNKNOWN
            }
        }
    }
}

enum class OutputFormat3ds(val extension: String, val label: String) {
    CCI("cci", ".cci (Azahar / Citra)"),
    THREE_DS("3ds", ".3ds (Cartridge Image)"),
    CIA("cia", ".cia (Installable Archive)")
}
