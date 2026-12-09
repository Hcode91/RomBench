package com.rombench.core.crypto

import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin, key-free 3DS AES keyset loader for user-supplied `aes_keys.txt`
 * (the same format used by Citra / Azahar). Contains NO hardcoded retail keys.
 *
 * Supported entries in `aes_keys.txt`:
 * - `generator=<32 hex>` (128-bit key scrambler constant)
 * - `common0=<32 hex>` .. `common5=<32 hex>` (or `slot0x3DKeyX` + `slot0x3DKeyY0`..`slot0x3DKeyY5`)
 * - `slot0x2CKeyX=<32 hex>`, `slot0x25KeyX=<32 hex>`, `slot0x18KeyX=<32 hex>`, `slot0x1BKeyX=<32 hex>`
 * - `slot0x<HH>KeyN=<32 hex>` (direct normal key override)
 */
class CtrKeySet(
    val generator: ByteArray?,
    private val keyXMap: Map<Int, ByteArray>,
    private val keyYMap: Map<Int, ByteArray>,
    private val normalKeyMap: Map<Int, ByteArray>,
    private val commonKeys: Map<Int, ByteArray>,
    private val commonKeyYs: Map<Int, ByteArray>
) {
    val loadedKeyCount: Int
        get() = keyXMap.size + normalKeyMap.size + commonKeys.size + commonKeyYs.size + (if (generator != null) 1 else 0)

    fun hasCommonKey(index: Int): Boolean {
        if (commonKeys.containsKey(index)) return true
        return generator != null && keyXMap.containsKey(0x3D) && commonKeyYs.containsKey(index)
    }

    fun getCommonKey(index: Int): ByteArray {
        val keyY = commonKeyYs[index]
        val keyX = keyXMap[0x3D]
        if (keyX != null && keyY != null && generator != null) {
            return scramble(keyX, keyY)
        }
        commonKeys[index]?.let { return it.copyOf() }
        if (keyY != null && keyX == null) {
            error("Found common$index in aes_keys.txt, but slot0x3DKeyX is missing (required to derive Common Key $index).")
        }
        if (keyY != null && generator == null) {
            error("Found common$index in aes_keys.txt, but 'generator' is missing (required to derive Common Key $index).")
        }
        error("Missing common$index (or slot0x3DKeyY$index) in aes_keys.txt")
    }

    fun getKeyX(slot: Int): ByteArray {
        return keyXMap[slot]?.copyOf()
            ?: error("Missing slot0x%02XKeyX in aes_keys.txt".format(slot))
    }

    fun getNormalKey(slot: Int, keyY: ByteArray): ByteArray {
        normalKeyMap[slot]?.let { return it.copyOf() }
        val keyX = getKeyX(slot)
        return scramble(keyX, keyY)
    }

    /**
     * 3DS hardware AES key scrambler:
     * NormalKey = ROL128((ROL128(KeyX, 2) XOR KeyY) + Generator, 87)
     */
    fun scramble(keyX: ByteArray, keyY: ByteArray): ByteArray {
        val gen = generator
            ?: error("Missing 'generator' constant in aes_keys.txt (required for 3DS key derivation)")
        require(keyX.size == 16 && keyY.size == 16 && gen.size == 16) {
            "AES keys and generator must be 16 bytes (128 bits)"
        }
        val x = BigInteger(1, keyX)
        val y = BigInteger(1, keyY)
        val c = BigInteger(1, gen)

        val xRol2 = rol128(x, 2)
        val xored = xRol2.xor(y)
        val summed = xored.add(c).and(MASK_128)
        val result = rol128(summed, 87)
        return toFixed16Bytes(result)
    }

    companion object {
        private val MASK_128: BigInteger = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)

        private val SLOT_KEY_REGEX = Regex("""^slot0x([0-9a-fA-F]{2})key([xyn])(\d*)$""", RegexOption.IGNORE_CASE)
        private val COMMON_KEY_REGEX = Regex("""^common(\d+)$""", RegexOption.IGNORE_CASE)

        fun parseAesKeys(file: File): CtrKeySet {
            require(file.exists() && file.isFile) { "aes_keys.txt not found: ${file.absolutePath}" }
            return parseAesKeysText(file.readText())
        }

        fun parseAesKeysText(content: String): CtrKeySet {
            var generator: ByteArray? = null
            val keyX = mutableMapOf<Int, ByteArray>()
            val keyY = mutableMapOf<Int, ByteArray>()
            val normal = mutableMapOf<Int, ByteArray>()
            val common = mutableMapOf<Int, ByteArray>()
            val commonY = mutableMapOf<Int, ByteArray>()

            for (rawLine in content.lineSequence()) {
                val line = rawLine.removePrefix("\uFEFF").substringBefore('#').trim()
                if (line.isEmpty() || '=' !in line) continue
                val (kRaw, vRaw) = line.split('=', limit = 2)
                val keyName = kRaw.trim()
                val hexVal = vRaw.trim().replace(" ", "")
                if (hexVal.length != 32) continue
                val bytes = hexToBytes(hexVal) ?: continue

                if (keyName.equals("generator", ignoreCase = true) ||
                    keyName.equals("generatorConstant", ignoreCase = true) ||
                    keyName.equals("generator_constant", ignoreCase = true) ||
                    keyName.equals("hardwareConstant", ignoreCase = true) ||
                    keyName.equals("hardware_constant", ignoreCase = true)
                ) {
                    generator = bytes
                    continue
                }

                // In Citra / Azahar / GodMode9 aes_keys.txt, common0..common5 are slot 0x3D KeyY values
                val commonMatch = COMMON_KEY_REGEX.matchEntire(keyName)
                if (commonMatch != null) {
                    commonY[commonMatch.groupValues[1].toInt()] = bytes
                    continue
                }

                val slotMatch = SLOT_KEY_REGEX.matchEntire(keyName)
                if (slotMatch != null) {
                    val slot = slotMatch.groupValues[1].toInt(16)
                    val kind = slotMatch.groupValues[2].lowercase()
                    val subIdx = slotMatch.groupValues[3]
                    when {
                        slot == 0x3D && kind == "y" && subIdx.isNotEmpty() -> {
                            commonY[subIdx.toInt()] = bytes
                        }
                        kind == "x" -> keyX[slot] = bytes
                        kind == "y" -> keyY[slot] = bytes
                        kind == "n" -> normal[slot] = bytes
                    }
                }
            }

            return CtrKeySet(
                generator = generator,
                keyXMap = keyX,
                keyYMap = keyY,
                normalKeyMap = normal,
                commonKeys = common,
                commonKeyYs = commonY
            )
        }

        private fun rol128(value: BigInteger, bits: Int): BigInteger {
            val shift = bits and 127
            val left = value.shiftLeft(shift).and(MASK_128)
            val right = value.shiftRight(128 - shift)
            return left.or(right)
        }

        private fun toFixed16Bytes(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            val out = ByteArray(16)
            val copyLen = minOf(raw.size, 16)
            val srcPos = raw.size - copyLen
            val dstPos = 16 - copyLen
            System.arraycopy(raw, srcPos, out, dstPos, copyLen)
            return out
        }

        fun hexToBytes(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val hi = Character.digit(hex[i * 2], 16)
                val lo = Character.digit(hex[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }
    }
}

/**
 * Parser for user-supplied 3DS `seeddb.bin` files (per-title 16-byte seeds for 9.6+ seed crypto).
 */
class SeedDb(private val seedsByTitleId: Map<Long, ByteArray>) {
    val size: Int get() = seedsByTitleId.size

    fun getSeed(titleIdBigEndian: Long): ByteArray? = seedsByTitleId[titleIdBigEndian]?.copyOf()

    companion object {
        fun parse(file: File): SeedDb {
            require(file.exists() && file.isFile) { "seeddb.bin not found: ${file.absolutePath}" }
            return parseBytes(file.readBytes())
        }

        fun parseBytes(data: ByteArray): SeedDb {
            require(data.size >= 16) { "Invalid seeddb.bin: file too small (${data.size} bytes)" }
            val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val count = buf.int
            require(count >= 0 && 16L + count.toLong() * 32L <= data.size.toLong()) {
                "Invalid seeddb.bin header: count=$count exceeds file size ${data.size}"
            }
            val map = HashMap<Long, ByteArray>(count)
            for (i in 0 until count) {
                val entryOffset = 16 + i * 32
                val titleId = buf.getLong(entryOffset)
                val seed = data.copyOfRange(entryOffset + 8, entryOffset + 24)
                map[titleId] = seed
            }
            return SeedDb(map)
        }
    }
}
