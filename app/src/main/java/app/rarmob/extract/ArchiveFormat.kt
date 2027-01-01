package app.rarmob.extract

enum class ArchiveFormat(val nativeCode: Int) {
    LIBARCHIVE(0),
    RAR(1),
    SEVEN_Z(2);

    companion object {
        fun fromNative(code: Int): ArchiveFormat =
            entries.firstOrNull { it.nativeCode == code } ?: LIBARCHIVE
    }
}

data class ArchiveInspection(
    val format: ArchiveFormat,
    val entries: List<ArchiveEntry>
)
