package com.rombench.core.assets

/**
 * Binary XML used by Gamelion's Claw engine (`*.xml.bin`: fonts, text strings, level scripts).
 *
 * ```
 * u32 stringTableSize, then that many bytes of NUL-terminated UTF-8 strings
 * u32 elementCount
 * token stream:
 *   0x01 element start: u32 nameOffset, u32, u32, u32   (last three: engine bookkeeping)
 *   0x02 attributes:    u8 count, count x (u32 nameOffset, u32 valueOffset)
 *   0x03 text:          u32 valueOffset
 *   0x04 element end
 * ```
 * The stream must end exactly at EOF with all elements closed and the element count matching.
 */
object ClawBinaryXml {

    fun looksLikeBinaryXml(d: ByteArray): Boolean {
        if (d.size < 30) return false
        val n = u32(d, 0)
        return n in 2 until d.size - 8 && d[4 + n - 1].toInt() == 0 && (d[8 + n].toInt() and 0xFF) == 1
    }

    fun toXml(d: ByteArray): String {
        val n = u32(d, 0)
        require(n in 1 until d.size - 8) { "Bad string table size" }
        val tableStart = 4
        fun str(off: Int): String {
            require(off in 0 until n) { "String offset $off out of range" }
            var e = tableStart + off
            while (e < tableStart + n && d[e].toInt() != 0) e++
            return String(d, tableStart + off, e - tableStart - off, Charsets.UTF_8)
        }
        var p = 4 + n
        val expected = u32(d, p); p += 4
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        val stack = ArrayList<String>()
        val hadText = ArrayList<Boolean>()
        var tagOpen = false
        var count = 0
        fun closeStart() { if (tagOpen) { sb.append('>'); tagOpen = false } }
        while (p < d.size) {
            when (d[p++].toInt() and 0xFF) {
                1 -> {
                    require(p + 16 <= d.size) { "Element truncated" }
                    closeStart()
                    val name = str(u32(d, p)); p += 16
                    sb.append('\n').append("  ".repeat(stack.size)).append('<').append(name)
                    stack += name; hadText += false; tagOpen = true; count++
                }
                2 -> {
                    require(tagOpen && p < d.size) { "Attributes outside a start tag" }
                    val k = d[p++].toInt() and 0xFF
                    require(p + k * 8 <= d.size) { "Attributes truncated" }
                    repeat(k) {
                        sb.append(' ').append(str(u32(d, p))).append("=\"").append(escape(str(u32(d, p + 4)), true)).append('"')
                        p += 8
                    }
                }
                3 -> {
                    require(stack.isNotEmpty() && p + 4 <= d.size) { "Text outside an element" }
                    closeStart()
                    sb.append(escape(str(u32(d, p)), false)); p += 4
                    hadText[hadText.size - 1] = true
                }
                4 -> {
                    require(stack.isNotEmpty()) { "Unbalanced end tag" }
                    val name = stack.removeAt(stack.size - 1)
                    val text = hadText.removeAt(hadText.size - 1)
                    when {
                        tagOpen -> { sb.append("/>"); tagOpen = false }
                        text -> sb.append("</").append(name).append('>')
                        else -> sb.append('\n').append("  ".repeat(stack.size)).append("</").append(name).append('>')
                    }
                }
                else -> throw IllegalArgumentException("Unknown token at ${p - 1}")
            }
        }
        require(stack.isEmpty()) { "Unclosed elements" }
        require(count == expected) { "Element count $count != header $expected" }
        return sb.append('\n').toString()
    }

    private fun escape(s: String, attr: Boolean): String {
        val sb = StringBuilder(s.length)
        for (c in s) when (c) {
            '&' -> sb.append("&amp;"); '<' -> sb.append("&lt;"); '>' -> sb.append("&gt;")
            '"' -> if (attr) sb.append("&quot;") else sb.append(c)
            else -> sb.append(c)
        }
        return sb.toString()
    }

    private fun u32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
}
