package dev.nexora.core.storage

import dev.nexora.core.model.Capability
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.flow.Flow

enum class WriteMode {
    /** Помилка [StorageError.AlreadyExists], якщо файл уже є. */
    CreateNew,

    /** Створити або повністю замінити вміст. */
    Overwrite,
}

/**
 * Єдиний контракт доступу до сховища (розділ 3.4 ТЗ).
 *
 * Усі методи можуть кидати [StorageError]. Скасування виражається через
 * `CancellationException`. Блокувальні потоки, що повертаються з [openRead] та
 * [openWrite], викликач читає й закриває поза головним потоком.
 */
interface StorageProvider {
    val id: ProviderId
    val capabilities: Set<Capability>

    suspend fun stat(path: StoragePath): FileEntry

    /** Порції записів каталогу; повне завантаження каталогу до показу не допускається. */
    fun list(path: StoragePath): Flow<List<FileEntry>>

    /** Потік читання з вказаного зміщення. Ненульове [offset] вимагає [Capability.RandomAccessRead]. */
    suspend fun openRead(path: StoragePath, offset: Long = 0L): InputStream

    suspend fun openWrite(path: StoragePath, mode: WriteMode = WriteMode.CreateNew): OutputStream

    suspend fun createDirectory(path: StoragePath)

    /** Перейменовує об'єкт у межах того самого каталогу й повертає новий шлях. */
    suspend fun rename(path: StoragePath, newName: String): StoragePath

    suspend fun delete(path: StoragePath, recursive: Boolean = false)

    /** Власне переміщення провайдера; потребує [Capability.ServerSideMove]. */
    suspend fun move(source: StoragePath, destination: StoragePath): Unit =
        throw StorageError.Unsupported("move")

    /** Власне копіювання провайдера; потребує [Capability.ServerSideCopy]. */
    suspend fun copy(source: StoragePath, destination: StoragePath): Unit =
        throw StorageError.Unsupported("copy")

    /** Вільне місце на носії або `null`, якщо провайдер його не повідомляє. */
    suspend fun freeSpaceBytes(path: StoragePath): Long? = null
}

fun StorageProvider.supports(capability: Capability): Boolean = capability in capabilities

fun StorageProvider.requireCapability(capability: Capability, operation: String) {
    if (!supports(capability)) throw StorageError.Unsupported(operation)
}
