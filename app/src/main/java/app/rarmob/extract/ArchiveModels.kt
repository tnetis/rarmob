package app.rarmob.extract

data class ArchiveEntry(
    val type: Int,
    val size: Long,
    val encrypted: Boolean,
    val path: String
) {
    val isDirectory: Boolean get() = type == TYPE_DIRECTORY
    val isRegularFile: Boolean get() = type == TYPE_FILE

    companion object {
        const val TYPE_FILE = 1
        const val TYPE_DIRECTORY = 2
    }
}

data class ArchiveListing(
    val archiveName: String,
    val entries: List<ArchiveEntry>,
    val format: ArchiveFormat = ArchiveFormat.LIBARCHIVE
) {
    val fileCount: Int get() = entries.count { it.isRegularFile }
    val hasEncryptedEntries: Boolean get() = entries.any { it.encrypted }

    val totalUncompressedBytes: Long
        get() = entries.fold(0L) { total, entry ->
            if (!entry.isRegularFile || entry.size <= 0L) {
                total
            } else if (total > Long.MAX_VALUE - entry.size) {
                Long.MAX_VALUE
            } else {
                total + entry.size
            }
        }
}

data class ExtractionSummary(
    val extractedFiles: Int,
    val skippedEntries: Int
)
