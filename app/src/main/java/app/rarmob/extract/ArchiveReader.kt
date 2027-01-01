package app.rarmob.extract

import android.content.Context
import android.net.Uri
import app.rarmob.nativebridge.ExtractCallback
import app.rarmob.nativebridge.NativeArchive
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

object ArchiveReader {
    const val MAX_TOTAL_BYTES = 8L * 1024L * 1024L * 1024L
    const val MAX_ENTRIES = 100_000

    fun inspect(context: Context, uri: Uri, password: ByteArray?): List<ArchiveEntry> {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Cannot open archive")
        descriptor.use {
            val lines = NativeArchive.list(it.fd, password)
            return ArchiveLineParser.parseLines(lines)
        }
    }

    fun extract(
        context: Context,
        archiveUri: Uri,
        password: ByteArray?,
        callback: ExtractCallback
    ): Int {
        val descriptor = context.contentResolver.openFileDescriptor(archiveUri, "r")
            ?: throw IOException("Cannot open archive")
        descriptor.use {
            return NativeArchive.extract(
                it.fd,
                password,
                MAX_TOTAL_BYTES,
                MAX_ENTRIES,
                callback
            )
        }
    }
}
