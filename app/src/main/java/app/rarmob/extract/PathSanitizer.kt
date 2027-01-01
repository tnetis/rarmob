package app.rarmob.extract

/**
 * Rejects unsafe archive paths before they are mapped to Storage Access Framework
 * documents. Returns a normalized relative path using '/' separators, or null if
 * the path must be skipped.
 */
object PathSanitizer {
    const val MAX_SEGMENT_LENGTH = 200
    private val DRIVE_PREFIX = Regex("^[A-Za-z]:")

    fun sanitize(raw: String): String? {
        if (raw.isEmpty() || raw.indexOf('\u0000') >= 0) return null

        val normalized = raw.replace('\\', '/')
        if (normalized.startsWith("/")) return null
        if (DRIVE_PREFIX.containsMatchIn(normalized)) return null

        val clean = ArrayList<String>()
        for (segment in normalized.split('/')) {
            if (segment.isEmpty() || segment == ".") continue
            if (segment == "..") return null
            if (segment.length > MAX_SEGMENT_LENGTH) return null
            for (ch in segment) {
                if (ch.code < 0x20 || ch.code == 0x7f) return null
                if (ch == ':' || ch == '\u0000') return null
            }
            clean.add(segment)
        }

        if (clean.isEmpty()) return null
        return clean.joinToString("/")
    }
}
