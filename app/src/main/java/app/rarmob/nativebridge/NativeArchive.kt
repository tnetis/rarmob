package app.rarmob.nativebridge

interface ExtractCallback {
    fun isCancelled(): Boolean
    fun makeDirectory(pathHex: String): Boolean
    fun openFile(pathHex: String, size: Long): Int
    fun onProgress(bytes: Long)
}

object NativeArchive {
    init {
        System.loadLibrary("rarmob")
    }

    external fun detectFormat(fd: Int): Int
    external fun list(fd: Int, password: ByteArray?): Array<String>
    external fun extract(
        fd: Int,
        password: ByteArray?,
        maxTotalBytes: Long,
        maxEntries: Int,
        callback: ExtractCallback
    ): Int

    external fun listRar(fd: Int, password: ByteArray?): Array<String>
    external fun extractRar(
        fd: Int,
        password: ByteArray?,
        maxTotalBytes: Long,
        maxEntries: Int,
        callback: ExtractCallback
    ): Int

    external fun list7z(fd: Int, password: ByteArray?): Array<String>
    external fun extract7z(
        fd: Int,
        password: ByteArray?,
        maxTotalBytes: Long,
        maxEntries: Int,
        callback: ExtractCallback
    ): Int
}
