package app.rarmob.extract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RawNameUtilsTest {
    @Test
    fun derivesOutputNameFromGzipArchiveName() {
        assertEquals("notes.txt", RawNameUtils.gzipOutputName("notes.txt.gz"))
        assertEquals("archive", RawNameUtils.gzipOutputName("archive.GZIP"))
        assertEquals("file", RawNameUtils.gzipOutputName("file.Gz"))
    }

    @Test
    fun returnsNullForNonGzipOrEmptyBase() {
        assertNull(RawNameUtils.gzipOutputName("archive.tgz"))
        assertNull(RawNameUtils.gzipOutputName("archive.zip"))
        assertNull(RawNameUtils.gzipOutputName(".gz"))
    }
}
