package app.rarmob.extract

import org.junit.Assert.assertEquals
import org.junit.Test

class FileNameUtilsTest {
    @Test
    fun returnsDesiredWhenNoCollision() {
        assertEquals("report.pdf", FileNameUtils.uniqueName(setOf("other.txt"), "report.pdf"))
    }

    @Test
    fun appendsCounterBeforeExtension() {
        assertEquals(
            "report (1).pdf",
            FileNameUtils.uniqueName(setOf("report.pdf"), "report.pdf")
        )
        assertEquals(
            "report (2).pdf",
            FileNameUtils.uniqueName(setOf("report.pdf", "report (1).pdf"), "report.pdf")
        )
    }

    @Test
    fun comparesCaseInsensitively() {
        assertEquals(
            "readme (1).md",
            FileNameUtils.uniqueName(setOf("README.MD"), "readme.md")
        )
    }

    @Test
    fun handlesNamesWithoutExtensionAndDotfiles() {
        assertEquals("archive (1)", FileNameUtils.uniqueName(setOf("archive"), "archive"))
        assertEquals(".profile (1)", FileNameUtils.uniqueName(setOf(".profile"), ".profile"))
        assertEquals("file. (1)", FileNameUtils.uniqueName(setOf("file."), "file."))
    }
}
