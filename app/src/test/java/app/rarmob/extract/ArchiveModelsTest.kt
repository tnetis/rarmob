package app.rarmob.extract

import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveModelsTest {
    @Test
    fun mapsNativeFormatCodes() {
        assertEquals(ArchiveFormat.LIBARCHIVE, ArchiveFormat.fromNative(0))
        assertEquals(ArchiveFormat.RAR, ArchiveFormat.fromNative(1))
        assertEquals(ArchiveFormat.SEVEN_Z, ArchiveFormat.fromNative(2))
        assertEquals(ArchiveFormat.LIBARCHIVE, ArchiveFormat.fromNative(99))
    }

    @Test
    fun sumsOnlyRegularFilesWithSaturation() {
        val listing = ArchiveListing(
            "test.zip",
            listOf(
                ArchiveEntry(ArchiveEntry.TYPE_FILE, 100, false, "a"),
                ArchiveEntry(ArchiveEntry.TYPE_DIRECTORY, 999, false, "dir"),
                ArchiveEntry(ArchiveEntry.TYPE_FILE, -5, false, "b"),
                ArchiveEntry(ArchiveEntry.TYPE_FILE, Long.MAX_VALUE, false, "c")
            )
        )
        assertEquals(Long.MAX_VALUE, listing.totalUncompressedBytes)
        assertEquals(3, listing.fileCount)
    }
}
