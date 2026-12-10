package com.rombench.core.inspector

import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile

/**
 * Checks a dump against No-Intro / Redump DAT files the user imported.
 *
 * DATs are read from Logiqx XML (`<game name=…><rom name size crc sha1/>`) or ClrMamePro text
 * (`game ( name "…" rom ( name … size … crc … sha1 … ) )`) and saved as a small tab-separated
 * index per DAT so lookups don't need the original file.
 */
object DumpVerifier {

    data class DatEntry(val size: Long, val crc: String, val sha1: String?, val game: String, val rom: String, val serial: String? = null)
    data class DatInfo(val file: File, val name: String, val entries: Int)

    sealed class Result {
        data class Match(val game: String, val rom: String, val datName: String, val sha1: String, val crc: String) : Result()
        data class NoMatch(val sha1: String, val crc: String, val sameSizeCandidates: Int) : Result()
        object NoSizeMatch : Result()
        object NoDats : Result()
    }

    // ---------- parsing ----------

    private val xmlGame = Regex("<(game|machine)\\s[^>]*?name\\s*=\\s*\"([^\"]*)\"[^>]*>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL)
    private val xmlRom = Regex("<rom\\s([^>]*?)/?>", RegexOption.DOT_MATCHES_ALL)
    private val xmlAttr = Regex("(\\w+)\\s*=\\s*\"([^\"]*)\"")
    private val xmlHeaderName = Regex("<header>.*?<name>(.*?)</name>", RegexOption.DOT_MATCHES_ALL)

    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&amp;", "&")

    fun parseDat(text: String): Pair<String?, List<DatEntry>> {
        val out = ArrayList<DatEntry>()
        if (text.trimStart().startsWith("<")) {
            val header = xmlHeaderName.find(text)?.groupValues?.get(1)?.let(::unescape)
            for (g in xmlGame.findAll(text)) {
                val game = unescape(g.groupValues[2])
                val gameSerial = Regex("<serial>(.*?)</serial>").find(g.groupValues[3])?.groupValues?.get(1)?.let(::unescape)
                for (r in xmlRom.findAll(g.groupValues[3])) {
                    val a = xmlAttr.findAll(r.groupValues[1]).associate { it.groupValues[1].lowercase() to unescape(it.groupValues[2]) }
                    val size = a["size"]?.toLongOrNull() ?: continue
                    val crc = a["crc"]?.lowercase() ?: continue
                    out += DatEntry(size, crc, a["sha1"]?.lowercase(), game, a["name"] ?: game, a["serial"] ?: gameSerial)
                }
            }
            return header to out
        }
        // ClrMamePro text: tokenise into words, quoted strings and brackets.
        val tokens = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() -> i++
                c == '(' || c == ')' -> { tokens += c.toString(); i++ }
                c == '"' -> { val e = text.indexOf('"', i + 1).let { if (it < 0) text.length else it }; tokens += "\u0000" + text.substring(i + 1, e); i = e + 1 }
                else -> { var e = i; while (e < text.length && !text[e].isWhitespace() && text[e] != '(' && text[e] != ')') e++; tokens += text.substring(i, e); i = e }
            }
        }
        fun value(t: String) = t.removePrefix("\u0000")
        var header: String? = null
        var p = 0
        // Reads "key value key ( … )" pairs inside one bracket block; returns pairs and nested blocks.
        fun block(): Pair<Map<String, String>, List<Pair<String, Map<String, String>>>> {
            val kv = HashMap<String, String>(); val kids = ArrayList<Pair<String, Map<String, String>>>()
            while (p < tokens.size && tokens[p] != ")") {
                val key = tokens[p++].lowercase()
                if (p < tokens.size && tokens[p] == "(") { p++; val (k2, _) = block(); kids += key to k2 }
                else if (p < tokens.size && tokens[p] != ")") kv.putIfAbsent(key, value(tokens[p++]))
            }
            p++ // ')'
            return kv to kids
        }
        while (p < tokens.size) {
            val word = tokens[p++].lowercase()
            if (p < tokens.size && tokens[p] == "(") {
                p++
                val (kv, kids) = block()
                when (word) {
                    "clrmamepro" -> header = kv["name"]
                    "game", "machine" -> {
                        val game = kv["name"] ?: continue
                        for ((k, r) in kids) if (k == "rom") {
                            val size = r["size"]?.toLongOrNull() ?: continue
                            val crc = r["crc"]?.lowercase() ?: continue
                            out += DatEntry(size, crc, r["sha1"]?.lowercase(), game, r["name"] ?: game, r["serial"] ?: kv["serial"])
                        }
                    }
                }
            }
        }
        return header to out
    }

    // ---------- library on disk ----------

    /** Imports a .dat (or every .dat/.xml inside a .zip) into [libraryDir]. Returns what was added. */
    fun importDat(source: File, displayName: String, libraryDir: File): List<DatInfo> {
        libraryDir.mkdirs()
        val texts = ArrayList<Pair<String, String>>()
        val head = source.inputStream().use { val b = ByteArray(4); val n = it.read(b); b.copyOf(maxOf(n, 0)) }
        if (head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            ZipFile(source).use { z ->
                for (e in z.entries()) {
                    if (e.isDirectory) continue
                    val n = e.name.lowercase()
                    if (!n.endsWith(".dat") && !n.endsWith(".xml")) continue
                    require(e.size < 512L * 1024 * 1024) { "DAT inside zip is too large" }
                    texts += e.name.substringAfterLast('/') to z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                }
            }
        } else {
            require(source.length() < 512L * 1024 * 1024) { "DAT is too large" }
            texts += displayName to source.readText(Charsets.UTF_8)
        }
        require(texts.isNotEmpty()) { "No .dat file found" }
        val added = ArrayList<DatInfo>()
        for ((fileName, text) in texts) {
            val (header, entries) = parseDat(text)
            if (entries.isEmpty()) continue
            val name = header?.takeIf { it.isNotBlank() } ?: fileName.substringBeforeLast('.')
            val safe = name.replace(Regex("[^A-Za-z0-9 ._()-]"), "_").take(100)
            val f = File(libraryDir, "$safe.idx")
            f.bufferedWriter().use { w ->
                w.write("#\t$name\t${entries.size}\n")
                for (e in entries) w.write("${e.size}\t${e.crc}\t${e.sha1 ?: ""}\t${e.game.replace('\t', ' ')}\t${e.rom.replace('\t', ' ')}\t${normSerial(e.serial)}\n")
            }
            added += DatInfo(f, name, entries.size)
        }
        require(added.isNotEmpty()) { "The DAT has no games with sizes and CRCs" }
        return added
    }

    fun list(libraryDir: File): List<DatInfo> =
        (libraryDir.listFiles { f -> f.name.endsWith(".idx") } ?: emptyArray()).mapNotNull { f ->
            val first = f.bufferedReader().use { it.readLine() } ?: return@mapNotNull null
            val p = first.split('\t')
            if (p.size < 3 || p[0] != "#") null else DatInfo(f, p[1], p[2].toIntOrNull() ?: 0)
        }.sortedBy { it.name.lowercase() }

    private fun entriesWithSize(libraryDir: File, size: Long): List<Pair<String, DatEntry>> {
        val out = ArrayList<Pair<String, DatEntry>>()
        val prefix = "$size\t"
        for (dat in list(libraryDir)) {
            dat.file.bufferedReader().useLines { lines ->
                lines.drop(1).filter { it.startsWith(prefix) }.forEach { l ->
                    val p = l.split('\t')
                    if (p.size >= 5) out += dat.name to DatEntry(size, p[1], p[2].ifEmpty { null }, p[3], p[4])
                }
            }
        }
        return out
    }

    /** Serials compared without dashes/underscores/case: "ULUS10041" == "ULUS-10041". */
    fun normSerial(s: String?): String = s?.uppercase()?.filter { it.isLetterOrDigit() } ?: ""

    /** Game names whose DAT serial equals [serial] (e.g. 3DS product code CTR-P-BP4J, PSP ULUS-10041). */
    fun lookupSerial(libraryDir: File, serial: String?): List<String> {
        val key = normSerial(serial)
        if (key.length < 4) return emptyList()
        val out = LinkedHashSet<String>()
        for (dat in list(libraryDir)) dat.file.bufferedReader().useLines { lines ->
            lines.drop(1).forEach { l ->
                if (l.endsWith("\t$key")) l.split('\t').getOrNull(3)?.let { out += it }
            }
        }
        return out.toList()
    }

    /** Serials to try for a file, in the forms Redump / No-Intro DATs use. */
    fun serialCandidates(info: RomInfo, identity: GameIdentity?): List<String> {
        val out = ArrayList<String>()
        info.productCode?.let { out += it }
        identity?.serial?.let { out += it }
        val id = (identity?.serial ?: info.titleId)?.takeIf { it.length >= 4 }
        if (id != null && (info.platform == ConsolePlatform.GAMECUBE || info.platform == ConsolePlatform.WII)) {
            val region = when (id[3]) { 'E' -> "USA"; 'P' -> "EUR"; 'J' -> "JPN"; 'K' -> "KOR"; 'D' -> "GER"; 'F' -> "FRA"; 'S' -> "SPA"; 'I' -> "ITA"; else -> null }
            if (region != null) out += (if (info.platform == ConsolePlatform.WII) "RVL" else "DL-DOL") + "-" + id.take(4) + "-" + region
        }
        return out.distinct()
    }

    /** Well-known DATs (libretro-database copies of No-Intro / Redump) offered for one-tap download. */
    data class DatPreset(val label: String, val path: String) {
        val url get() = "https://raw.githubusercontent.com/libretro/libretro-database/master/metadat/" +
            path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") } + ".dat"
    }

    val presets = listOf(
        DatPreset("3DS cartridges", "no-intro/Nintendo - Nintendo 3DS"),
        DatPreset("3DS eShop (CIA)", "no-intro/Nintendo - Nintendo 3DS (Digital)"),
        DatPreset("PSP", "redump/Sony - PlayStation Portable"),
        DatPreset("PS1", "redump/Sony - PlayStation"),
        DatPreset("PS2", "redump/Sony - PlayStation 2"),
        DatPreset("GameCube", "redump/Nintendo - GameCube"),
        DatPreset("Wii", "redump/Nintendo - Wii")
    )

    // ---------- verification ----------

    /** Hashes [file] (only when some DAT entry has the same size) and looks it up. */
    fun verify(file: File, libraryDir: File, onProgress: ((Float) -> Unit)? = null): Result {
        if (list(libraryDir).isEmpty()) return Result.NoDats
        val candidates = entriesWithSize(libraryDir, file.length())
        if (candidates.isEmpty()) return Result.NoSizeMatch
        val (crc, sha1) = hash(file, onProgress)
        val hit = candidates.firstOrNull { (_, e) -> e.sha1 != null && e.sha1 == sha1 }
            ?: candidates.firstOrNull { (_, e) -> e.sha1 == null && e.crc.trimStart('0') == crc.trimStart('0') }
        return if (hit != null) Result.Match(hit.second.game, hit.second.rom, hit.first, sha1, crc)
        else Result.NoMatch(sha1, crc, candidates.size)
    }

    fun hash(file: File, onProgress: ((Float) -> Unit)? = null): Pair<String, String> {
        val crc = CRC32(); val sha = MessageDigest.getInstance("SHA-1")
        val total = file.length().coerceAtLeast(1); var done = 0L; var lastReport = 0L
        val buf = ByteArray(1 shl 20)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf); if (n < 0) break
                crc.update(buf, 0, n); sha.update(buf, 0, n); done += n
                if (onProgress != null && done - lastReport > (16 shl 20)) { lastReport = done; onProgress(done.toFloat() / total) }
            }
        }
        return "%08x".format(crc.value) to sha.digest().joinToString("") { "%02x".format(it) }
    }
}
