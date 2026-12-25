package io.github.reeperetter.nexora.storage

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import dev.nexora.data.saf.SafBackend
import dev.nexora.data.saf.SafBackendException
import dev.nexora.data.saf.SafDocument
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Реалізація [SafBackend] поверх `ContentResolver` і `DocumentsContract` для одного дерева документів.
 * Вся логіка шляхів, кешу й перевірки конфліктів живе в `SafStorageProvider`; тут лише виклики системи
 * та переклад її винятків.
 */
class ContentResolverSafBackend(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SafBackend {

    override val rootDocumentId: String = DocumentsContract.getTreeDocumentId(treeUri)

    private fun documentUri(documentId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)

    override suspend fun stat(documentId: String): SafDocument? = withContext(io) {
        try {
            guarded {
                resolver.query(documentUri(documentId), PROJECTION, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.toDocument() else null
                }
            }
        } catch (e: SafBackendException.NotFound) {
            null
        }
    }

    override fun children(documentId: String): Flow<List<SafDocument>> = flow {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val cursor = guarded { resolver.query(uri, PROJECTION, null, null, null) }
            ?: throw SafBackendException.Io("The document provider returned no data")
        cursor.use { rows ->
            val batch = ArrayList<SafDocument>(BATCH_SIZE)
            while (rows.moveToNext()) {
                batch += rows.toDocument()
                if (batch.size >= BATCH_SIZE) {
                    emit(batch.toList())
                    batch.clear()
                }
            }
            if (batch.isNotEmpty()) emit(batch.toList())
        }
    }.flowOn(io)

    override suspend fun createFile(parentId: String, name: String, mimeType: String): SafDocument = create(parentId, mimeType, name)

    override suspend fun createDirectory(parentId: String, name: String): SafDocument =
        create(parentId, SafBackend.DIRECTORY_MIME_TYPE, name)

    private suspend fun create(parentId: String, mimeType: String, name: String): SafDocument = withContext(io) {
        val created = guarded { DocumentsContract.createDocument(resolver, documentUri(parentId), mimeType, name) }
            ?: throw SafBackendException.Io("Could not create '$name'")
        stat(DocumentsContract.getDocumentId(created)) ?: throw SafBackendException.NotFound()
    }

    override suspend fun openRead(documentId: String, offset: Long): InputStream = withContext(io) {
        guarded {
            val uri = documentUri(documentId)
            if (offset == 0L) {
                resolver.openInputStream(uri) ?: throw SafBackendException.Io("Could not open the document")
            } else {
                val descriptor = resolver.openFileDescriptor(uri, "r") ?: throw SafBackendException.Io("Could not open the document")
                val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                try {
                    stream.channel.position(offset)
                } catch (e: IOException) {
                    stream.close()
                    throw SafBackendException.Unsupported("seek")
                }
                stream
            }
        }
    }

    override suspend fun openWrite(documentId: String, truncate: Boolean): OutputStream = withContext(io) {
        guarded {
            resolver.openOutputStream(documentUri(documentId), if (truncate) "wt" else "w")
                ?: throw SafBackendException.Io("Could not open the document for writing")
        }
    }

    override suspend fun delete(documentId: String) {
        withContext(io) {
            val deleted = guarded { DocumentsContract.deleteDocument(resolver, documentUri(documentId)) }
            if (!deleted) throw SafBackendException.Io("Could not delete the document")
        }
    }

    override suspend fun rename(documentId: String, newName: String): SafDocument = withContext(io) {
        val renamed = guarded { DocumentsContract.renameDocument(resolver, documentUri(documentId), newName) }
            ?: throw SafBackendException.Io("Could not rename the document")
        stat(DocumentsContract.getDocumentId(renamed)) ?: throw SafBackendException.NotFound()
    }

    override suspend fun move(documentId: String, sourceParentId: String, targetParentId: String): SafDocument = withContext(io) {
        val moved = guarded {
            DocumentsContract.moveDocument(resolver, documentUri(documentId), documentUri(sourceParentId), documentUri(targetParentId))
        } ?: throw SafBackendException.Unsupported("move")
        stat(DocumentsContract.getDocumentId(moved)) ?: throw SafBackendException.NotFound()
    }

    /** Перекладає винятки системи на [SafBackendException]. */
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: SafBackendException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: SecurityException) {
        throw SafBackendException.AccessDenied(e)
    } catch (e: FileNotFoundException) {
        throw SafBackendException.NotFound(e)
    } catch (e: UnsupportedOperationException) {
        throw SafBackendException.Unsupported(e.message ?: "operation")
    } catch (e: IllegalArgumentException) {
        throw SafBackendException.NotFound(e)
    } catch (e: IOException) {
        throw SafBackendException.Io(e.message ?: "I/O error", e)
    } catch (e: IllegalStateException) {
        throw SafBackendException.Io(e.message ?: "Document provider error", e)
    }

    private fun Cursor.toDocument() = SafDocument(
        id = getString(0),
        name = getString(1).orEmpty(),
        mimeType = getString(2) ?: "application/octet-stream",
        sizeBytes = if (isNull(3)) null else getLong(3),
        modifiedAtMillis = if (isNull(4)) null else getLong(4),
    )

    private companion object {
        const val BATCH_SIZE = 256

        val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
    }
}
