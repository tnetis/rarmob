package app.rarmob.extract

import android.content.Context
import android.net.Uri
import app.rarmob.nativebridge.ExtractCallback
import app.rarmob.nativebridge.NativeArchive
import java.io.IOException

object ArchiveReader {
    const val MAX_TOTAL_BYTES = 8L * 1024L * 1024L * 1024L
    const val MAX_ENTRIES = 100_000

    fun inspect(context: Context, uri: Uri, password: ByteArray?): ArchiveInspection {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Cannot open archive")
        descriptor.use {
            val format = ArchiveFormat.fromNative(NativeArchive.detectFormat(it.fd))
            val lines = when (format) {
                ArchiveFormat.LIBARCHIVE -> NativeArchive.list(it.fd, password)
                ArchiveFormat.RAR -> NativeArchive.listRar(it.fd, password)
                ArchiveFormat.SEVEN_Z -> NativeArchive.list7z(it.fd, password)
            }
            return ArchiveInspection(format, ArchiveLineParser.parseLines(lines))
        }
    }

    fun extract(
        context: Context,
        archiveUri: Uri,
        format: ArchiveFormat,
        password: ByteArray?,
        callback: ExtractCallback
    ): Int {
        val descriptor = context.contentResolver.openFileDescriptor(archiveUri, "r")
            ?: throw IOException("Cannot open archive")
        descriptor.use {
            return when (format) {
                ArchiveFormat.LIBARCHIVE -> NativeArchive.extract(
                    it.fd,
                    password,
                    MAX_TOTAL_BYTES,
                    MAX_ENTRIES,
                    callback
                )
                ArchiveFormat.RAR -> NativeArchive.extractRar(
                    it.fd,
                    password,
                    MAX_TOTAL_BYTES,
                    MAX_ENTRIES,
                    callback
                )
                ArchiveFormat.SEVEN_Z -> NativeArchive.extract7z(
                    it.fd,
                    password,
                    MAX_TOTAL_BYTES,
                    MAX_ENTRIES,
                    callback
                )
            }
        }
    }
}
