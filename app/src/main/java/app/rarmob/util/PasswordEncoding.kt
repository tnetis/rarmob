package app.rarmob.util

import java.nio.CharBuffer
import java.util.Arrays

object PasswordEncoding {
    /**
     * Converts UTF-16 chars to UTF-8 bytes without creating an intermediate String,
     * then wipes the supplied char array.
     */
    fun toUtf8AndWipe(chars: CharArray): ByteArray {
        try {
            if (chars.isEmpty()) return ByteArray(0)
            val encoded = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(chars))
            val result = ByteArray(encoded.remaining())
            encoded.get(result)
            if (encoded.hasArray()) {
                Arrays.fill(encoded.array(), 0.toByte())
            }
            return result
        } finally {
            chars.fill('\u0000')
        }
    }

    fun wipe(bytes: ByteArray?) {
        if (bytes != null) Arrays.fill(bytes, 0.toByte())
    }
}
