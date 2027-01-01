package app.rarmob.extract

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import app.rarmob.nativebridge.ExtractCallback
import java.io.IOException

/**
 * Maps sanitized relative archive paths into a user-selected SAF document tree.
 * All destination writes happen through DocumentsContract, so the app needs no
 * storage permissions. Callbacks are invoked from the extraction worker thread.
 */
class SafDestination(
    context: Context,
    private val treeUri: Uri,
    private val rawOutputName: String?,
    private val selectedPaths: Set<String>?,
    private val cancelProbe: () -> Boolean
) : ExtractCallback {

    private data class DirNode(
        val uri: Uri,
        val children: MutableMap<String, String>
    )

    private val resolver: ContentResolver = context.contentResolver
    private val rootDocumentId: String = DocumentsContract.getTreeDocumentId(treeUri)
    private val rootUri: Uri =
        DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocumentId)
    private val directories = HashMap<String, DirNode>()
    private val createdFiles = ArrayList<Uri>()
    private val createdDirectories = ArrayList<Uri>()

    private var extractedFiles = 0
    private var skippedEntries = 0
    private var lastDisplayPath = ""
    private var disposed = false

    var progressListener: ((Long, String) -> Unit)? = null

    init {
        directories[""] = DirNode(rootUri, queryChildren(rootUri, rootDocumentId))
    }

    fun summary(): ExtractionSummary = ExtractionSummary(extractedFiles, skippedEntries)

    /**
     * Best-effort removal of everything created by this session, used when the
     * user cancels or an error aborts extraction.
     */
    fun rollback() {
        if (disposed) return
        disposed = true
        for (uri in createdFiles.asReversed()) {
            deleteQuietly(uri)
        }
        for (uri in createdDirectories.asReversed()) {
            deleteQuietly(uri)
        }
    }

    override fun isCancelled(): Boolean = cancelProbe()

    override fun makeDirectory(pathHex: String): Boolean {
        if (selectedPaths != null && selectedPaths.isNotEmpty()) {
            // Only selected files are extracted; parent folders are created lazily.
            return false
        }
        val raw = ArchiveLineParser.decodeHex(pathHex)
        val normalized = raw?.let { PathSanitizer.sanitize(it) }
        if (normalized == null) {
            skippedEntries++
            return false
        }
        getDirectory(normalized.split('/'))
        return true
    }

    override fun openFile(pathHex: String, size: Long): Int {
        val raw = ArchiveLineParser.decodeHex(pathHex)
        val normalizedRaw = raw?.let { PathSanitizer.sanitize(it) }
        if (normalizedRaw == null) {
            skippedEntries++
            return -1
        }
        val normalized = if (normalizedRaw == "data" && rawOutputName != null) {
            rawOutputName
        } else {
            normalizedRaw
        }
        if (selectedPaths != null && selectedPaths.isNotEmpty() &&
            normalized !in selectedPaths) {
            return -1
        }

        val segments = normalized.split('/')
        val fileName = segments.last()
        val parent = getDirectory(segments.subList(0, segments.size - 1))
        val uniqueName = FileNameUtils.uniqueName(parent.children.keys, fileName)
        val uri = DocumentsContract.createDocument(
            resolver,
            parent.uri,
            MIME_TYPE_FILE,
            uniqueName
        ) ?: throw IOException("Cannot create destination file")

        val documentId = DocumentsContract.getDocumentId(uri)
        parent.children[uniqueName.lowercase()] = documentId
        createdFiles.add(uri)

        val descriptor = resolver.openFileDescriptor(uri, "w")
            ?: throw IOException("Cannot open destination file")
        return try {
            val fd = descriptor.detachFd()
            extractedFiles++
            lastDisplayPath = normalized
            fd
        } catch (e: Exception) {
            runCatching { descriptor.close() }
            throw IOException("Cannot open destination file", e)
        }
    }

    override fun onProgress(bytes: Long) {
        progressListener?.invoke(bytes, lastDisplayPath)
    }

    private fun getDirectory(segments: List<String>): DirNode {
        var node = directories.getValue("")
        val key = StringBuilder()
        for (segment in segments) {
            val lower = segment.lowercase()
            if (key.isNotEmpty()) key.append('/')
            key.append(lower)
            val cacheKey = key.toString()

            val cached = directories[cacheKey]
            if (cached != null) {
                node = cached
                continue
            }

            val existingId = node.children[lower]
            if (existingId != null) {
                val existingUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existingId)
                val child = DirNode(existingUri, queryChildren(existingUri, existingId))
                directories[cacheKey] = child
                node = child
                continue
            }

            val createdUri = DocumentsContract.createDocument(
                resolver,
                node.uri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                segment
            ) ?: throw IOException("Cannot create destination folder")

            val createdId = DocumentsContract.getDocumentId(createdUri)
            node.children[lower] = createdId
            createdDirectories.add(createdUri)

            val child = DirNode(createdUri, HashMap())
            directories[cacheKey] = child
            node = child
        }
        return node
    }

    private fun queryChildren(parentUri: Uri, parentDocumentId: String): MutableMap<String, String> {
        val children = HashMap<String, String>()
        val childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        try {
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idIndex =
                    cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex =
                    cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (idIndex < 0 || nameIndex < 0) return@use
                while (cursor.moveToNext()) {
                    val id = cursor.getString(idIndex) ?: continue
                    val name = cursor.getString(nameIndex) ?: continue
                    children[name.lowercase()] = id
                }
            }
        } catch (e: Exception) {
            throw IOException("Cannot read destination folder", e)
        }
        return children
    }

    private fun deleteQuietly(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: Exception) {
            // Best-effort cleanup only.
        }
    }

    private companion object {
        const val MIME_TYPE_FILE = "application/octet-stream"
    }
}
