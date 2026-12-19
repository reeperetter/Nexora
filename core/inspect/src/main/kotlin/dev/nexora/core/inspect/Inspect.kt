package dev.nexora.core.inspect

import dev.nexora.core.model.FileKind
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext

enum class HashAlgorithm(val javaName: String) {
    MD5("MD5"),
    SHA1("SHA-1"),
    SHA256("SHA-256"),
}

/**
 * Обчислює контрольні суми файлу за один прохід, потоково, без завантаження в пам'ять (розділ 6.2 ТЗ).
 * Повертає шістнадцяткові значення в нижньому регістрі. [onProgress] отримує обсяг прочитаного.
 */
suspend fun StorageProvider.checksums(
    path: StoragePath,
    algorithms: Set<HashAlgorithm>,
    io: CoroutineDispatcher = Dispatchers.IO,
    bufferSize: Int = 64 * 1024,
    onProgress: suspend (processedBytes: Long) -> Unit = {},
): Map<HashAlgorithm, String> {
    val digests = algorithms.associateWith { MessageDigest.getInstance(it.javaName) }
    openRead(path).use { input ->
        withContext(io) {
            val buffer = ByteArray(bufferSize)
            var processed = 0L
            while (true) {
                ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digests.values.forEach { it.update(buffer, 0, read) }
                processed += read
                onProgress(processed)
            }
        }
    }
    return digests.mapValues { (_, digest) -> digest.digest().joinToString("") { "%02x".format(it) } }
}

/** Контрольна сума файлу одним алгоритмом; див. [checksums]. */
suspend fun StorageProvider.checksum(
    path: StoragePath,
    algorithm: HashAlgorithm,
    io: CoroutineDispatcher = Dispatchers.IO,
    bufferSize: Int = 64 * 1024,
    onProgress: suspend (processedBytes: Long) -> Unit = {},
): String = checksums(path, setOf(algorithm), io, bufferSize, onProgress).getValue(algorithm)

/** Підсумок за вмістом папки. [inaccessible] рахує каталоги, які не вдалося прочитати. */
data class FolderStats(
    val files: Long = 0,
    val directories: Long = 0,
    val totalBytes: Long = 0,
    val inaccessible: Long = 0,
)

/**
 * Рахує файли, папки й загальний розмір вмісту [path] (розділ 6.2 ТЗ). Потік видає проміжні підсумки
 * під час обходу, останнє значення остаточне. Каталог, який не вдалося прочитати, не зупиняє підрахунок.
 * Символьні посилання не розкриваються.
 */
fun StorageProvider.measure(path: StoragePath, emitEvery: Int = 200): Flow<FolderStats> = flow {
    var stats = FolderStats()
    var sinceEmit = 0
    val pending = ArrayDeque<StoragePath>()
    pending.addLast(path)
    emit(stats)
    while (pending.isNotEmpty()) {
        val dir = pending.removeLast()
        val children = try {
            list(dir).toList().flatten()
        } catch (e: StorageError) {
            stats = stats.copy(inaccessible = stats.inaccessible + 1)
            continue
        }
        for (child in children) {
            stats = when (child.kind) {
                FileKind.Directory -> {
                    pending.addLast(child.path)
                    stats.copy(directories = stats.directories + 1)
                }
                FileKind.File -> stats.copy(files = stats.files + 1, totalBytes = stats.totalBytes + (child.sizeBytes ?: 0L))
                else -> stats
            }
            if (++sinceEmit >= emitEvery) {
                sinceEmit = 0
                emit(stats)
            }
        }
    }
    emit(stats)
}
