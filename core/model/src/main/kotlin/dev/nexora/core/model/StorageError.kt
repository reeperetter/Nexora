package dev.nexora.core.model

/**
 * Типізовані помилки сховища.
 *
 * Скасування операції сюди не входить: воно виражається через `CancellationException`
 * з корутин і не повинно перехоплюватися як помилка сховища.
 */
sealed class StorageError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class AccessDenied(val path: StoragePath, cause: Throwable? = null) :
        StorageError("Access denied: $path", cause)

    class NotFound(val path: StoragePath, cause: Throwable? = null) :
        StorageError("Not found: $path", cause)

    class AlreadyExists(val path: StoragePath, cause: Throwable? = null) :
        StorageError("Already exists: $path", cause)

    class DirectoryNotEmpty(val path: StoragePath, cause: Throwable? = null) :
        StorageError("Directory not empty: $path", cause)

    class InsufficientSpace(val path: StoragePath, val requiredBytes: Long? = null, cause: Throwable? = null) :
        StorageError("Insufficient space at $path", cause)

    class ConnectionLost(cause: Throwable? = null) : StorageError("Connection lost", cause)

    class Unsupported(val operation: String) : StorageError("Operation not supported: $operation")

    class Io(message: String, cause: Throwable? = null) : StorageError(message, cause)
}
