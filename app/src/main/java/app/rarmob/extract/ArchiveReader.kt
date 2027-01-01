package app.rarmob.extract

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import app.rarmob.nativebridge.ExtractCallback
import app.rarmob.nativebridge.NativeArchive
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

object ArchiveReader {
    const val MAX_TOTAL_BYTES = 8L * 1024L * 1024L * 1024L
    const val MAX_ENTRIES = 100_000

    private class PreparedArchive(
        val descriptor: ParcelFileDescriptor,
        private val tempFile: File?
    ) : Closeable {
        override fun close() {
            runCatching { descriptor.close() }
            tempFile?.let { file -> runCatching { file.delete() } }
        }
    }

    private fun resolveAlternateUri(context: Context, uri: Uri): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            val mediaUri = MediaStore.getMediaUri(context, uri)
            if (mediaUri != null && mediaUri != uri) mediaUri else null
        } catch (_: Exception) {
            null
        }
    }

    private fun openDescriptorDirect(context: Context, uri: Uri): ParcelFileDescriptor {
        if (uri.scheme == "file") {
            val path = uri.path ?: throw IOException("Cannot open archive")
            return ParcelFileDescriptor.open(
                File(path),
                ParcelFileDescriptor.MODE_READ_ONLY
            )
        }
        return context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Cannot open archive")
    }

    private fun openDescriptor(context: Context, uri: Uri): ParcelFileDescriptor {
        return try {
            openDescriptorDirect(context, uri)
        } catch (first: Exception) {
            val alternate = resolveAlternateUri(context, uri) ?: throw first
            try {
                openDescriptorDirect(context, alternate)
            } catch (_: Exception) {
                throw first
            }
        }
    }

    private fun openStream(context: Context, uri: Uri): InputStream {
        if (uri.scheme == "file") {
            val path = uri.path ?: throw IOException("Cannot open archive")
            return FileInputStream(File(path))
        }
        return context.contentResolver.openInputStream(uri)
            ?: throw IOException("Cannot open archive")
    }

    private fun isRegularFile(descriptor: ParcelFileDescriptor): Boolean {
        return try {
            val stat = Os.fstat(descriptor.fileDescriptor)
            (stat.st_mode and OsConstants.S_IFMT) == OsConstants.S_IFREG
        } catch (_: Exception) {
            false
        }
    }

    private fun copyToCache(context: Context, uri: Uri, cause: Exception): PreparedArchive {
        val tempFile = File.createTempFile("rarmob-input-", ".tmp", context.cacheDir)
        try {
            val input = try {
                openStream(context, uri)
            } catch (first: Exception) {
                val alternate = resolveAlternateUri(context, uri) ?: throw first
                openStream(context, alternate)
            }
            input.use { stream ->
                FileOutputStream(tempFile).use { output ->
                    stream.copyTo(output)
                }
            }
            val copy = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            return PreparedArchive(copy, tempFile)
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            throw IOException(e.message ?: cause.message ?: "Cannot open archive", cause)
        }
    }

    private fun prepareArchive(context: Context, uri: Uri): PreparedArchive {
        val descriptor = try {
            openDescriptor(context, uri)
        } catch (e: Exception) {
            return copyToCache(context, uri, e)
        }
        if (isRegularFile(descriptor)) {
            return PreparedArchive(descriptor, null)
        }

        // Some document providers serve files through pipes or other non-seekable
        // descriptors. Copy those into the private cache so ZIP/7z/RAR readers can
        // seek, then delete the private copy as soon as the operation ends.
        val tempFile = File.createTempFile(
            "rarmob-input-",
            ".tmp",
            context.cacheDir
        )
        try {
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            }
            val copy = ParcelFileDescriptor.open(
                tempFile,
                ParcelFileDescriptor.MODE_READ_ONLY
            )
            return PreparedArchive(copy, tempFile)
        } catch (e: Exception) {
            runCatching { descriptor.close() }
            runCatching { tempFile.delete() }
            throw IOException("Cannot read archive input", e)
        }
    }

    fun inspect(context: Context, uri: Uri, password: ByteArray?): ArchiveInspection {
        prepareArchive(context, uri).use { prepared ->
            val fd = prepared.descriptor.fd
            val format = ArchiveFormat.fromNative(NativeArchive.detectFormat(fd))
            val lines = when (format) {
                ArchiveFormat.LIBARCHIVE -> NativeArchive.list(fd, password)
                ArchiveFormat.RAR -> NativeArchive.listRar(fd, password)
                ArchiveFormat.SEVEN_Z -> NativeArchive.list7z(fd, password)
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
        prepareArchive(context, archiveUri).use { prepared ->
            val fd = prepared.descriptor.fd
            return when (format) {
                ArchiveFormat.LIBARCHIVE -> NativeArchive.extract(
                    fd,
                    password,
                    MAX_TOTAL_BYTES,
                    MAX_ENTRIES,
                    callback
                )
                ArchiveFormat.RAR -> NativeArchive.extractRar(
                    fd,
                    password,
                    MAX_TOTAL_BYTES,
                    MAX_ENTRIES,
                    callback
                )
                ArchiveFormat.SEVEN_Z -> NativeArchive.extract7z(
                    fd,
                    password,
                    MAX_TOTAL_BYTES,
                    MAX_ENTRIES,
                    callback
                )
            }
        }
    }
}
