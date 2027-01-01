package app.rarmob.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordEncodingTest {
    @Test
    fun encodesUtf8AndWipesChars() {
        val chars = "sécret".toCharArray()
        val bytes = PasswordEncoding.toUtf8AndWipe(chars)
        assertEquals("sécret", String(bytes, Charsets.UTF_8))
        assertTrue(chars.all { it == '\u0000' })
    }

    @Test
    fun handlesEmptyAndSupplementaryCharacters() {
        val empty = PasswordEncoding.toUtf8AndWipe(CharArray(0))
        assertEquals(0, empty.size)

        val chars = "\uD83D\uDD10pass".toCharArray()
        val bytes = PasswordEncoding.toUtf8AndWipe(chars)
        assertEquals("\uD83D\uDD10pass", String(bytes, Charsets.UTF_8))
        PasswordEncoding.wipe(bytes)
        assertTrue(bytes.all { it == 0.toByte() })
    }
}
