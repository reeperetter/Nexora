package dev.nexora.data.saf

import dev.nexora.core.model.Capability
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList

/**
 * Провайдер сховищ, доступних через Storage Access Framework: SD-карти, USB OTG та інші дерева документів
 * (розділ 4.2 ТЗ).
 *
 * [StoragePath] складається з назв, а SAF працює з ідентифікаторами документів. Провайдер пам'ятає
 * відповідність «шлях → ідентифікатор», що заповнюється під час читання каталогів, і щоразу перевіряє
 * документ свіжим запитом, тому застарілий кеш (файл змінили поза Nexora) лише призводить до повторного пошуку.
 */
class SafStorageProvider(
    override val id: ProviderId,
    private val backend: SafBackend,
    private val mimeTypeFor: (fileName: String) -> String = { "application/octet-stream" },
) : StorageProvider {

    override val capabilities: Set<Capability> = setOf(
        Capability.Write,
        Capability.Rename,
        Capability.ServerSideMove,
        Capability.RandomAccessRead,
    )

    private val ids = ConcurrentHashMap<List<String>, String>()

    override suspend fun stat(path: StoragePath): FileEntry = entryOf(path, resolve(path))

    /**
     * Ідентифікатор документа в системі для [path]. Потрібен, щоб передати файл іншому застосунку
     * через URI документа без копіювання.
     */
    suspend fun documentId(path: StoragePath): String = resolve(path).id

    override fun list(path: StoragePath): Flow<List<FileEntry>> = flow {
        val directory = resolve(path)
        if (!directory.isDirectory) throw StorageError.Io("Not a directory: $path")
        try {
            backend.children(directory.id).collect { batch ->
                val valid = batch.filter { StoragePath.isValidSegment(it.name) }
                valid.forEach { ids[path.segments + it.name] = it.id }
                if (valid.isNotEmpty()) emit(valid.map { entryOf(path.child(it.name), it) })
            }
        } catch (e: SafBackendException) {
            throw e.toStorageError(path)
        }
    }

    override suspend fun openRead(path: StoragePath, offset: Long): InputStream {
        require(offset >= 0) { "offset must not be negative" }
        val document = resolve(path)
        if (document.isDirectory) throw StorageError.Io("Is a directory: $path")
        return mapped(path) { backend.openRead(document.id, offset) }
    }

    override suspend fun openWrite(path: StoragePath, mode: WriteMode): OutputStream {
        val parent = path.parent ?: throw IllegalArgumentException("Cannot write to the root")
        val parentDocument = resolve(parent)
        if (!parentDocument.isDirectory) throw StorageError.NotFound(parent)

        if (mode == WriteMode.Overwrite) {
            val existing = lookupChild(path)
            if (existing != null) {
                if (existing.isDirectory) throw StorageError.Io("Is a directory: $path")
                return mapped(path) { backend.openWrite(existing.id, truncate = true) }
            }
        }
        val created = mapped(path) { backend.createFile(parentDocument.id, path.name, mimeTypeFor(path.name)) }
        if (created.name != path.name) {
            // Система сама підібрала інше ім'я: отже, такий об'єкт уже існує. Прибираємо зайву копію.
            discard(created.id)
            throw StorageError.AlreadyExists(path)
        }
        ids[path.segments] = created.id
        return mapped(path) { backend.openWrite(created.id, truncate = false) }
    }

    override suspend fun createDirectory(path: StoragePath) {
        val parent = path.parent ?: throw StorageError.AlreadyExists(path)
        val parentDocument = resolve(parent)
        if (!parentDocument.isDirectory) throw StorageError.NotFound(parent)
        val created = mapped(path) { backend.createDirectory(parentDocument.id, path.name) }
        if (created.name != path.name) {
            discard(created.id)
            throw StorageError.AlreadyExists(path)
        }
        ids[path.segments] = created.id
    }

    override suspend fun rename(path: StoragePath, newName: String): StoragePath {
        val parent = path.parent ?: throw IllegalArgumentException("Cannot rename the root")
        val target = parent.child(newName)
        val document = resolve(path)
        if (lookupChild(target) != null) throw StorageError.AlreadyExists(target)
        val renamed = mapped(path) { backend.rename(document.id, newName) }
        forget(path)
        ids[target.segments] = renamed.id
        return target
    }

    override suspend fun delete(path: StoragePath, recursive: Boolean) {
        require(!path.isRoot) { "Cannot delete the root" }
        val document = resolve(path)
        if (document.isDirectory && !recursive) {
            val hasChildren = mapped(path) { backend.children(document.id).toList().any { it.isNotEmpty() } }
            if (hasChildren) throw StorageError.DirectoryNotEmpty(path)
        }
        mapped(path) { backend.delete(document.id) }
        forget(path)
    }

    /**
     * Переміщення власною операцією системи. Каталог змінюється через `move`, а якщо назва відрізняється,
     * додатково перейменовується. Якщо система не вміє переміщувати, кидає [StorageError.Unsupported],
     * і виклик має перейти до копіювання.
     */
    override suspend fun move(source: StoragePath, destination: StoragePath) {
        require(source != destination && !source.isAncestorOf(destination)) { "Cannot move into itself" }
        val sourceParent = source.parent ?: throw IllegalArgumentException("Cannot move the root")
        val destinationParent = destination.parent ?: throw IllegalArgumentException("Cannot move onto the root")
        val document = resolve(source)
        val sourceParentDocument = resolve(sourceParent)
        val destinationParentDocument = resolve(destinationParent)
        if (!destinationParentDocument.isDirectory) throw StorageError.NotFound(destinationParent)
        if (lookupChild(destination) != null) throw StorageError.AlreadyExists(destination)

        var moved = if (sourceParentDocument.id == destinationParentDocument.id) {
            document
        } else {
            mapped(source) { backend.move(document.id, sourceParentDocument.id, destinationParentDocument.id) }
        }
        if (moved.name != destination.name) {
            moved = mapped(source) { backend.rename(moved.id, destination.name) }
        }
        forget(source)
        ids[destination.segments] = moved.id
    }

    // ---- відповідність шляхів і документів ----

    /** Свіжий документ за шляхом. Застарілий ідентифікатор з кешу призводить до одного повторного пошуку. */
    private suspend fun resolve(path: StoragePath): SafDocument {
        require(path.provider == id) { "Path belongs to another provider: $path" }
        if (path.isRoot) {
            return mapped(path) { backend.stat(backend.rootDocumentId) } ?: throw StorageError.NotFound(path)
        }
        repeat(2) {
            val cached = ids[path.segments]
            val document = if (cached != null) {
                mapped(path) { backend.stat(cached) }
            } else {
                findInParent(path)
            }
            if (document != null) return document
            forget(path)
        }
        throw StorageError.NotFound(path)
    }

    private suspend fun findInParent(path: StoragePath): SafDocument? {
        val parent = path.parent ?: return null
        val parentDocument = resolve(parent)
        if (!parentDocument.isDirectory) return null
        val children = mapped(parent) { backend.children(parentDocument.id).toList().flatten() }
        children.filter { StoragePath.isValidSegment(it.name) }.forEach { ids[parent.segments + it.name] = it.id }
        return children.firstOrNull { it.name == path.name }
    }

    /** Існуючий об'єкт із такою назвою або `null`, якщо його немає. Каталог-батько має існувати. */
    private suspend fun lookupChild(path: StoragePath): SafDocument? {
        val cached = ids[path.segments]
        if (cached != null) {
            val document = mapped(path) { backend.stat(cached) }
            if (document != null) return document
            forget(path)
        }
        return findInParent(path)
    }

    private fun forget(path: StoragePath) {
        ids.keys.removeAll { it.size >= path.segments.size && it.subList(0, path.segments.size) == path.segments }
    }

    private suspend fun discard(documentId: String) {
        try {
            backend.delete(documentId)
        } catch (e: SafBackendException) {
            // зайву копію не вдалося прибрати: головна помилка важливіша
        }
    }

    private fun entryOf(path: StoragePath, document: SafDocument): FileEntry {
        val directory = document.isDirectory
        return FileEntry(
            path = path,
            kind = if (directory) FileKind.Directory else FileKind.File,
            sizeBytes = if (directory) null else document.sizeBytes,
            modifiedAtMillis = document.modifiedAtMillis,
            mimeType = if (directory || document.mimeType == "application/octet-stream") null else document.mimeType,
        )
    }

    private inline fun <T> mapped(path: StoragePath, block: () -> T): T = try {
        block()
    } catch (e: SafBackendException) {
        throw e.toStorageError(path)
    }

    private fun SafBackendException.toStorageError(path: StoragePath): StorageError = when (this) {
        is SafBackendException.NotFound -> StorageError.NotFound(path, this)
        is SafBackendException.AccessDenied -> StorageError.AccessDenied(path, this)
        is SafBackendException.Unsupported -> StorageError.Unsupported(operation)
        is SafBackendException.Io -> StorageError.Io(message ?: "I/O error at $path", this)
    }
}
