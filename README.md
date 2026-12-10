# RomBench — Android Emulation Utility Toolkit

[![Android CI](https://github.com/Hcode91/RomBench/actions/workflows/build.yml/badge.svg)](https://github.com/Hcode91/RomBench/actions/workflows/build.yml)

**RomBench** is a native Android (**Kotlin + Jetpack Compose + Material 3**) toolkit for multi-console emulation workflows: ROM inspection, format conversion, RomFS & texture extraction/repacking, ROM patching, and LayeredFS mod management — designed to run on-device with Android Scoped Storage (Storage Access Framework).

---

## Supported Tools by Platform

> **Backend legend:**
> - **Built-in** — Pure Kotlin/JVM implementation; works out of the box on all Android ABIs with no external binaries.
> - **Optional NDK** — Extensible native bridge (`NativeToolBridge` / JNI); activates automatically when the corresponding `.so` library is bundled in `jniLibs/`.

### Nintendo 3DS
| Tool | Formats / Scope | Backend | Notes |
| :--- | :--- | :--- | :--- |
| **ROM Inspector** | `.cia`, `.cci` / `.3ds` (NCSD), `.cxi` / `.cfa` (NCCH) | Built-in | Parses Title ID, product code, encryption state, partition count, RomFS offset/size, trimmable padding, and Title ID category (Game, Demo, Update, DLC, DSiWare, System). |
| **CIA → CCI Converter** | `.cia` → `.cci` / `.3ds` | Built-in | Repacks decrypted 3DS CIA title contents into a bootable NCSD cartridge image for Azahar / Citra. |
| **CCI / 3DS Trimmer** | `.cci`, `.3ds` | Built-in | Strips unused trailing `0xFF` cartridge padding while preserving all NCSD partitions. |
| **Encrypted CIA/NCCH Decryption** | Encrypted `.cia` → decrypted `.cci` / `.3ds` | Built-in (key-free) | Pure-Kotlin streaming AES-128-CBC (Title Key) + AES-128-CTR (NCCH, including 7.x/New3DS/9.6+ seed crypto) using user-supplied `aes_keys.txt` and `seeddb.bin`. Contains zero embedded keys. |
| **RomFS Extractor & Repacker** | Decrypted `.cci` / `.3ds` / `.cxi` & standalone `.romfs` | Built-in | Reads/extracts RomFS directly from `.cci`/`.3ds`/`.cxi`/`.romfs` and repacks modified directories back into bootable `.cci` images (with full 3-level SHA-256 IVFC hash trees) or `.romfs`. |
| **PICA200 Texture Codec** | `RGBA8`, `RGB8`, `RGB565`, `RGBA5551`, `RGBA4444`, `LA8`, `A8` | Built-in | Decodes and encodes 3DS PICA200 8×8 Morton-swizzled textures. |
| **Texture Pack Manager** | `.zip` → Azahar `load/textures/<TitleID>/` | Built-in | Works in the emulator's real folder (you pick it once). Install packs from `.zip` and switch them on/off per game. |
| **LayeredFS Mod Manager** | Azahar/Citra (`load/mods/<TitleID>/`), Luma3DS (`luma/titles/<TitleID>/`) | Built-in | Works in the emulator's real mods folder. Install mods from `.zip`, keep several versions per game and switch which one is on. Off = folder renamed `<TitleID>.<Name>.disabled`; nothing is deleted. |

### PlayStation Portable (PSP)
| Tool | Formats / Scope | Backend | Notes |
| :--- | :--- | :--- | :--- |
| **ROM Inspector** | `.cso` (CISO v1), ISO-9660 `.iso` | Built-in | Reads uncompressed size, compression ratio, block size, CISO version/alignment, and ISO Volume ID. |
| **ISO → CSO Compressor** | `.iso` → `.cso` | Built-in | Compresses PSP ISO-9660 disc images into CISO v1 using raw Deflate blocks (automatically stores incompressible blocks raw). |
| **CSO → ISO Decompressor** | `.cso` → `.iso` | Built-in | Restores CISO v1 archives back to standard uncompressed `.iso` images. |
| **Custom Texture Pack Manager** | `.png`, `.zim`, `.dds` (`PSP/TEXTURES/<GameID>/`) | Built-in | Scans PPSSPP texture packs and imports/exports `.zip` archives. |

### PlayStation 1 & PlayStation 2 (PS1 / PS2)
| Tool | Formats / Scope | Backend | Notes |
| :--- | :--- | :--- | :--- |
| **ROM Inspector** | `.chd` (MAME CHD v5), ISO-9660 `.iso` | Built-in | Parses CHD version, header/hunk/logical sizes, codecs, map/metadata offsets, and ISO-9660 Volume ID. |
| **Custom Texture Pack Manager** | `.png`, `.dds` (`textures/<Serial>/replacements/`) | Built-in | Scans PCSX2 / DuckStation texture replacement packs and imports/exports `.zip` archives. |
| **ISO / CUE / GDI → CHD** | `.iso`, `.cue`, `.gdi` → `.chd` | Optional NDK (`libchdman`) | Plugin hook registered in `NativeToolRegistry` for LZMA/FLAC/Zstd hunk encoding. |

### Nintendo GameCube & Wii
| Tool | Formats / Scope | Backend | Notes |
| :--- | :--- | :--- | :--- |
| **ROM Inspector** | GameCube `.iso`, Wii `.iso`, `.rvz`, `.wia` | Built-in | Identifies GameCube/Wii disc magic, Game ID, internal title, and RVZ/WIA format version. |
| **Custom Texture Pack Manager** | `.png`, `.dds` (`Load/Textures/<GameID>/`) | Built-in | Scans Dolphin texture packs and imports/exports `.zip` archives. |
| **ISO / GCM / WBFS → RVZ** | `.iso`, `.gcm`, `.wbfs` → `.rvz` | Optional NDK (`libdolphin_tool`) | Plugin hook registered in `NativeToolRegistry` for Dolphin RVZ lossless disc compression. |

### Nintendo Switch
| Tool | Formats / Scope | Backend | Notes |
| :--- | :--- | :--- | :--- |
| **ROM Inspector** | `.nsp` (PFS0), `.xci` | Built-in | Parses PFS0 embedded file count & string table size, and XCI cartridge capacity (1 GB – 32 GB). |
| **LayeredFS Mod Manager** | Atmosphere / Switch emulators (`atmosphere/contents/<TitleID>/`) | Built-in | Per-Title-ID mod toggling and file-level conflict detection. |

### Cross-Platform / Universal Tools
| Tool | Formats / Scope | Backend | Notes |
| :--- | :--- | :--- | :--- |
| **IPS Patcher** | `.ips` (Apply & Create) | Built-in | Supports standard records, RLE hunks, and optional 3-byte truncation. |
| **BPS Patcher** | `.bps` (BPS1 Apply) | Built-in | Full CRC32 integrity verification for source ROM, patched target ROM, and patch file. |
| **Lazy Batch `.zip` Processor** | `.zip` archives containing supported ROMs | Built-in | Converts one entry at a time, then saves every result to a folder you pick (`<zip name>_converted`). |
| **Android App Utilities** | Scoped Storage, Background Execution | Built-in | Storage Access Framework (`OpenDocument` / `CreateDocument`), `ConversionForegroundService` for long-running jobs, free-space pre-checks, and live log streaming. |

---

### xdelta patches
The patcher also applies xdelta3 / VCDIFF patches (`.xdelta`, `.vcdiff`), written from RFC 3284 (no DeltaPatcher or xdelta3 code). It streams window by window, so multi-GB disc images work, and checks xdelta3's per-window Adler-32, which catches a wrong base file. Patches that use xdelta3's secondary compression (LZMA / DJW / FGK) are refused with a clear message for now. The patch type is detected from the file's contents, not its extension.

### ROM Inspector: game name, icon and dump check
- **Name and icon from inside the file:** 3DS (SMDH from CIA meta or a decrypted ExeFS: title, publisher, 48×48 icon), PSP ISO/CSO (`PARAM.SFO` title and disc ID, `ICON0.PNG`), GameCube (`opening.bnr` banner and names), PS1/PS2 (serial from `SYSTEM.CNF`), RVZ/WIA (ID and title from the stored disc header). Encrypted 3DS content, Wii partitions and Switch files say why they can't be read.
- **Dump check:** compares the file's CRC32 + SHA-1 with No-Intro / Redump DATs. Settings downloads the libretro-database copies in one tap (3DS, 3DS eShop, PSP, PS1, PS2, GameCube, Wii) or imports any Logiqx XML / ClrMamePro `.dat` or a `.zip` of them. Files are only hashed when a DAT has an entry of the same size.
- **DAT names:** the product code / serial is looked up in the DATs, so discs with no name inside still show the game's name.

### Browse tab (in-app viewer)
Pick any folder (e.g. an extracted RomFS) and look inside files without converting anything first. Game formats are decoded on the fly by the same readers the converter uses.

- **Images:** Gamelion `.n3ds` textures, PNG/JPEG/WebP. Pixel-sharp zoom and pan, checkerboard behind transparency, list thumbnails.
- **Sprite atlases:** an atlas `.bin` beside its `.n3ds` opens as a grid of every rebuilt sprite.
- **Audio:** CWAV (`.adpcm`/`.bcwav`) and WAV/OGG/MP3 play with seek and loop.
- **Text:** Claw `.xml.bin` shows as XML; levels, configs and logs show as text.
- **Anything else:** a hex view of the first 4 KB. If a known format fails to decode, the reason is shown above the hex.
- **Save:** the save button writes the current file as PNG, WAV, XML or TXT. The last folder you picked is remembered.

### Game Asset Converter (Textures tab)
Converts an extracted RomFS (or any folder) into viewable files. Files are recognised by content, not extension. Output is written as a new folder (`<name>_converted`, or `RomBench_converted` inside a picked folder); originals are never changed. A `REPORT.txt` lists every file and what happened to it.

| Input | Output | Notes |
| :--- | :--- | :--- |
| Gamelion Claw `.n3ds` textures (`N3DS` magic) | `.png` | Header: texture w/h, visible w/h, bytes per pixel (3 = RGB8, 4 = RGBA8); LZ11-compressed PICA200 Morton tiles stored bottom-up. Cropped to the visible area. |
| CWAV audio (any extension, e.g. `.adpcm`) | `.wav` | PCM8, PCM16 and DSP-ADPCM, any channel count. IMA-ADPCM is copied raw for now. |
| Claw binary XML (`.xml.bin`) | `.xml` | Fonts, text strings, level scripts. String table + token stream (start/attrs/text/end); checked to end at EOF with the header's element count. |
| Claw sprite atlas (`name.bin` beside `name.n3ds`) | `name_atlas.json` + `name_sprites/…/*.png` | Each sprite is rebuilt from its pieces, including pieces stored rotated in the atlas. |
| Plain-text files (`.lvl`, `.nfo`, `.cst`, logs) | `.txt` | Copied with `.txt` added so phone viewers open them. |
| PICA200 shader (`DVLB`), anything else | copied unchanged | Listed in `REPORT.txt`. |

Checked against *10-in-1 Arcade Collection* (CTR-N-JAQE): all 527 textures, 144 sounds, 31 XML files and 7 atlases convert with no failures, and the Kotlin output matches an independent Python decoder byte-for-byte. Stereo music decodes with left/right correlation ≈ 0.9996, which only happens when DSP-ADPCM decoding is correct. Unit tests use synthetic fixtures only.

## Architecture

- **`:core`** — Pure Kotlin/JVM library with zero Android dependencies and fast JVM unit tests (`core/src/test/.../RomBenchCoreTest.kt`):
  - `com.rombench.core.inspector`: `RomInspector`, `TitleType3ds`
  - `com.rombench.core.converter`: `CiaToCciConverter`, `CsoConverter`, `BatchZipProcessor`, `NativeToolBridge` / `NativeToolRegistry`
  - `com.rombench.core.textures`: `RomFsArchive`, `Pica200TextureCodec`, `TexturePackManager`
  - `com.rombench.core.patcher`: `IpsPatcher`, `BpsPatcher`, `LayeredFsManager`
- **`:app`** — Android Jetpack Compose + Material 3 application (`minSdk = 26`, `targetSdk = 35`):
  - 4 primary tabs: **Inspect**, **Convert**, **Textures**, **Mods**
  - `Cia3dsBridge` for optional native `libcia3ds.so` integration
  - `ConversionForegroundService`, `SafFileHelper`, `SpaceCheck`, and `LogStream`

---

## Building & Testing

Requires **JDK 17+** and **Gradle 8.8** (with Android SDK `compileSdk = 35`).

```bash
# Run all :core JVM unit tests
gradle :core:test

# Assemble the Android debug APK
gradle :app:assembleDebug
```

Debug APK output path: `app/build/outputs/apk/debug/app-debug.apk`

CI builds run automatically on pushes and pull requests to `main` (and manually via `workflow_dispatch`) in [`.github/workflows/build.yml`](.github/workflows/build.yml), publishing `app-debug-apk` as a workflow artifact.
