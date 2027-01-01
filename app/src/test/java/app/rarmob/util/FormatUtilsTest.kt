package app.rarmob.util

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatUtilsTest {
    @Test
    fun formatsByteSizes() {
        assertEquals("0 B", FormatUtils.formatBytes(0))
        assertEquals("1023 B", FormatUtils.formatBytes(1023))
        assertEquals("1.0 KB", FormatUtils.formatBytes(1024))
        assertEquals("1.5 MB", FormatUtils.formatBytes(1572864))
    }
}
