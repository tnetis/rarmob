package app.rarmob.extract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArchiveLineParserTest {
    @Test
    fun parsesEntriesAndDecodesHexUtf8Path() {
        val path = "dir/ñandú.txt"
        val hex = path.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
        val entries = ArchiveLineParser.parseLines(
            arrayOf(
                "1|123|0|$hex",
                "2|-1|1|666f6c646572",
                "0|5|0|6c696e6b"
            )
        )
        assertEquals(3, entries.size)
        assertEquals(ArchiveEntry.TYPE_FILE, entries[0].type)
        assertEquals(123L, entries[0].size)
        assertEquals(false, entries[0].encrypted)
        assertEquals(path, entries[0].path)
        assertEquals(ArchiveEntry.TYPE_DIRECTORY, entries[1].type)
        assertEquals(0L, entries[1].size)
        assertEquals(true, entries[1].encrypted)
        assertEquals("folder", entries[1].path)
        assertEquals("link", entries[2].path)
    }

    @Test
    fun skipsMalformedLines() {
        val entries = ArchiveLineParser.parseLines(
            arrayOf(
                "",
                "1|2|3",
                "x|1|0|61",
                "1|bad|0|61",
                "1|1|0|6",
                "1|1|0|zz"
            )
        )
        assertEquals(0, entries.size)
    }

    @Test
    fun decodesEmptyHex() {
        assertEquals("", ArchiveLineParser.decodeHex(""))
        assertNull(ArchiveLineParser.decodeHex("a"))
        assertNull(ArchiveLineParser.decodeHex("zz"))
    }
}
