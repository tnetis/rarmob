package app.rarmob.extract

object RawNameUtils {
    private val GZIP_SUFFIX = Regex("(?i)\\.(gz|gzip)$")

    /**
     * For a raw gzip stream (not tar.gz), libarchive exposes the only entry as
     * "data". Derive a friendlier filename from the archive name when possible.
     */
    fun gzipOutputName(archiveName: String): String? {
        val match = GZIP_SUFFIX.find(archiveName) ?: return null
        if (match.range.first <= 0) return null
        return archiveName.substring(0, match.range.first)
    }
}
