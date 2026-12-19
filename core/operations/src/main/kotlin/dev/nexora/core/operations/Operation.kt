package dev.nexora.core.operations

import dev.nexora.core.model.StoragePath

/** Що робити, якщо в призначенні вже є файл із такою назвою. Каталоги завжди зливаються. */
enum class ConflictPolicy {
    /** Позначити файл як помилку й залишити обидва без змін. */
    Fail,

    /** Пропустити файл. */
    Skip,

    /** Замінити файл у призначенні. */
    Overwrite,

    /** Зберегти обидва: нове ім'я виду `назва (1).ext`. */
    KeepBoth,
}

/** Запит на файлову операцію (розділ 8 ТЗ). */
sealed interface Operation {
    data class Copy(
        val sources: List<StoragePath>,
        val destinationDir: StoragePath,
        val conflict: ConflictPolicy = ConflictPolicy.Fail,
    ) : Operation

    data class Move(
        val sources: List<StoragePath>,
        val destinationDir: StoragePath,
        val conflict: ConflictPolicy = ConflictPolicy.Fail,
    ) : Operation

    data class Delete(val paths: List<StoragePath>, val recursive: Boolean = true) : Operation

    /** Стискає [sources] у ZIP із назвою [archiveName] у [destinationDir]; за збігу імені додає `(n)`. */
    data class Compress(
        val sources: List<StoragePath>,
        val destinationDir: StoragePath,
        val archiveName: String,
    ) : Operation

    /** Розпаковує ZIP [archive] у нову папку з назвою архіву всередині [destinationDir]. */
    data class Extract(val archive: StoragePath, val destinationDir: StoragePath) : Operation
}

data class OperationProgress(
    val processedBytes: Long,
    val totalBytes: Long,
    val processedFiles: Int,
    val totalFiles: Int,
    val current: StoragePath?,
)

data class OperationResult(
    /** Кількість успішно оброблених файлів (для видалення: шляхів). */
    val succeeded: Int,
    val skipped: Int,
    val failed: List<Pair<StoragePath, Throwable>>,
) {
    val isSuccess: Boolean get() = failed.isEmpty()
}

sealed interface OperationEvent {
    data class Progress(val progress: OperationProgress) : OperationEvent
    data class ItemFailed(val path: StoragePath, val error: Throwable) : OperationEvent
    data class ItemSkipped(val path: StoragePath) : OperationEvent
    data class Finished(val result: OperationResult) : OperationEvent
}
