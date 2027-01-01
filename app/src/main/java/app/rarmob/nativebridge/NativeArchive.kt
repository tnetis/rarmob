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

    external fun list(fd: Int, password: ByteArray?): Array<String>
    external fun extract(
        fd: Int,
        password: ByteArray?,
        maxTotalBytes: Long,
        maxEntries: Int,
        callback: ExtractCallback
    ): Int
}
