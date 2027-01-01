package app.rarmob.extract

object ArchiveLineParser {
    private const val MAX_DECODED_PATH_BYTES = 16 * 1024

    /**
     * Parses entries returned by native code. Each line has the form
     * type|size|encrypted|hex(path) with ASCII-only fields.
     */
    fun parseLines(lines: Array<String>): List<ArchiveEntry> {
        val result = ArrayList<ArchiveEntry>(lines.size)
        for (line in lines) {
            val parts = line.split('|', limit = 4)
            if (parts.size != 4) continue
            val type = parts[0].toIntOrNull() ?: continue
            val size = parts[1].toLongOrNull() ?: continue
            val encrypted = parts[2] == "1"
            val path = decodeHex(parts[3]) ?: continue
            result.add(ArchiveEntry(type, if (size > 0L) size else 0L, encrypted, path))
        }
        return result
    }

    fun decodeHex(hex: String): String? {
        if (hex.length % 2 != 0) return null
        val byteCount = hex.length / 2
        if (byteCount > MAX_DECODED_PATH_BYTES) return null
        val bytes = ByteArray(byteCount)
        for (i in 0 until byteCount) {
            val high = hexValue(hex[i * 2])
            val low = hexValue(hex[i * 2 + 1])
            if (high < 0 || low < 0) return null
            bytes[i] = ((high shl 4) or low).toByte()
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun hexValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }
}
