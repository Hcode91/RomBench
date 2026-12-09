# RomBench — Android Emulation Utility Toolkit

A native Android (**Kotlin + Jetpack Compose + Material 3**) toolkit for multi-console emulation workflows: ROM inspection, format conversion, RomFS / texture extraction & repacking, ROM patching, and LayeredFS mod management.

## Architecture

- **`:core`** (Pure Kotlin/JVM library — zero Android dependencies, fast JVM unit tests):
  - `com.rombench.core.inspector.RomInspector`: Detects and parses headers for **Nintendo 3DS** (`.cia`, `.cci`/`.3ds`, `.cxi`/`.cfa`), **GameCube / Wii** (`.iso`, `.rvz`, `.wia`), **PS1 / PS2 / PSP** (`.iso`, `.cso`, `.chd`), and **Nintendo Switch** (`.nsp`, `.xci`).
  - `com.rombench.core.converter.CiaToCciConverter`: Pure-Kotlin `.cia` → `.cci` (NCSD) converter and `.cci`/`.3ds` padding trimmer.
  - `com.rombench.core.converter.CsoConverter`: Pure-Kotlin PSP `.iso` ↔ `.cso` (CISO v1) compressor & decompressor.
  - `com.rombench.core.converter.NativeToolBridge`: Extensible plugin interface for optional C++/Rust NDK libraries (`libchdman`, `libdolphin_tool`, `libxdelta3`).
  - `com.rombench.core.textures.RomFsArchive`: 3DS RomFS archive reader, extractor, and full directory repacker.
  - `com.rombench.core.textures.Pica200TextureCodec`: 3DS PICA200 8x8 Morton-swizzled texture decoder/encoder (`RGBA8`, `RGB8`, `RGB565`, `RGBA5551`, `RGBA4444`, `LA8`, `A8`).
  - `com.rombench.core.textures.TexturePackManager`: Multi-emulator custom texture pack scanner and zip importer/exporter (Azahar/Citra, Dolphin, PPSSPP, PCSX2/DuckStation).
  - `com.rombench.core.patcher.IpsPatcher` & `BpsPatcher`: Pure-Kotlin `.ips` (apply + create, RLE + truncation) and `.bps` (apply with full CRC32 verification) patchers.
  - `com.rombench.core.patcher.LayeredFsManager`: Per-Title-ID LayeredFS mod toggling and file-level conflict detection (3DS & Switch).
- **`:app`** (Android Jetpack Compose Material 3 UI):
  - Scoped-storage compatible via Storage Access Framework (`OpenDocument` / `CreateDocument`).
  - 4 tabs: **Inspect**, **Convert**, **Textures**, **Mods**.

## Building & Testing

```bash
# Run all :core unit tests
gradle :core:test

# Build the Android debug APK
gradle :app:assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`
