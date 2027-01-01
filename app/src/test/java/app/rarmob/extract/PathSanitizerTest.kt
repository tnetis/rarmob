package app.rarmob.extract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PathSanitizerTest {
    @Test
    fun acceptsNormalRelativePaths() {
        assertEquals("file.txt", PathSanitizer.sanitize("file.txt"))
        assertEquals("dir/sub/file.txt", PathSanitizer.sanitize("dir/sub/file.txt"))
        assertEquals("dir/sub/file.txt", PathSanitizer.sanitize("dir\\sub\\file.txt"))
        assertEquals("a/b", PathSanitizer.sanitize("./a/./b"))
        assertEquals("a/b", PathSanitizer.sanitize("a//b"))
        assertEquals("folder", PathSanitizer.sanitize("folder/"))
    }

    @Test
    fun rejectsTraversalAndAbsolutePaths() {
        assertNull(PathSanitizer.sanitize("../evil.txt"))
        assertNull(PathSanitizer.sanitize("a/../../b"))
        assertNull(PathSanitizer.sanitize("/etc/passwd"))
        assertNull(PathSanitizer.sanitize("\\windows\\system32"))
        assertNull(PathSanitizer.sanitize("C:\\evil"))
        assertNull(PathSanitizer.sanitize("c:evil"))
    }

    @Test
    fun rejectsEmptyAndControlCharacters() {
        assertNull(PathSanitizer.sanitize(""))
        assertNull(PathSanitizer.sanitize("."))
        assertNull(PathSanitizer.sanitize("./"))
        assertNull(PathSanitizer.sanitize("a\u0000b"))
        assertNull(PathSanitizer.sanitize("a\u0001b"))
        assertNull(PathSanitizer.sanitize("a/b:c"))
    }

    @Test
    fun enforcesSegmentLengthLimit() {
        val max = "a".repeat(PathSanitizer.MAX_SEGMENT_LENGTH)
        assertEquals(max, PathSanitizer.sanitize(max))
        assertNull(PathSanitizer.sanitize("a".repeat(PathSanitizer.MAX_SEGMENT_LENGTH + 1)))
    }
}
