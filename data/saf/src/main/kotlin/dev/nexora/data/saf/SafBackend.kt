package dev.nexora.data.saf

import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.flow.Flow

/** Один документ дерева Storage Access Framework. [id] непрозорий: його видає система. */
data class SafDocument(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val modifiedAtMillis: Long?,
) {
    val isDirectory: Boolean get() = mimeType == SafBackend.DIRECTORY_MIME_TYPE
}

/** Помилки бекенда SAF. Провайдер перетворює їх на `StorageError`, додаючи шлях. */
sealed class SafBackendException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NotFound(cause: Throwable? = null) : SafBackendException("Document not found", cause)
    class AccessDenied(cause: Throwable? = null) : SafBackendException("Access denied", cause)
    class Unsupported(val operation: String) : SafBackendException("Operation not supported: $operation")
    class Io(message: String, cause: Throwable? = null) : SafBackendException(message, cause)
}

/**
 * Доступ до одного дерева документів SAF (корінь SD-карти, USB-накопичувача чи вибрана папка).
 *
 * Android-реалізація обгортає `ContentResolver` і `DocumentsContract`. Увесь код, що не залежить від Android,
 * живе в [SafStorageProvider], тому його перевіряють звичайними тестами проти підробного бекенда.
 * Методи кидають [SafBackendException]; відсутній документ у [stat] позначається `null`.
 */
interface SafBackend {
    /** Ідентифікатор кореневого документа дерева. */
    val rootDocumentId: String

    suspend fun stat(documentId: String): SafDocument?

    /** Діти каталогу порціями. Бекенд сам обирає розмір порції. */
    fun children(documentId: String): Flow<List<SafDocument>>

    /**
     * Створює файл. Система може тихо змінити ім'я на `назва (1)`, якщо таке вже є: провайдер це перевіряє
     * за іменем у результаті.
     */
    suspend fun createFile(parentId: String, name: String, mimeType: String): SafDocument

    suspend fun createDirectory(parentId: String, name: String): SafDocument

    suspend fun openRead(documentId: String, offset: Long): InputStream

    /** [truncate] = `true` перезаписує вміст з нуля. */
    suspend fun openWrite(documentId: String, truncate: Boolean): OutputStream

    suspend fun delete(documentId: String)

    /** Повертає документ з новою назвою; ідентифікатор може змінитися. */
    suspend fun rename(documentId: String, newName: String): SafDocument

    /** Переміщує документ між каталогами без зміни назви. Кидає [SafBackendException.Unsupported], якщо система не вміє. */
    suspend fun move(documentId: String, sourceParentId: String, targetParentId: String): SafDocument

    companion object {
        const val DIRECTORY_MIME_TYPE = "vnd.android.document/directory"
    }
}
