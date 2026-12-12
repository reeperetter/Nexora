package dev.nexora.core.storage.testing

import dev.nexora.core.model.Capability
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.requireCapability
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Провайдер у пам'яті для тестів: еталонна реалізація контракту та основа для перевірки
 * логіки, яка не залежить від конкретного сховища.
 *
 * [batchSize] навмисно малий, щоб тести бачили список каталогу кількома порціями.
 */
class InMemoryStorageProvider(
    override val id: ProviderId = ProviderId("memory"),
    override val capabilities: Set<Capability> = DEFAULT_CAPABILITIES,
    private val batchSize: Int = 2,
    private val clock: () -> Long = System::currentTimeMillis,
) : StorageProvider {

    private class Node(val isDirectory: Boolean, var data: ByteArray, var modifiedAt: Long) {
        fun copy() = Node(isDirectory, data.copyOf(), modifiedAt)
    }

    private val lock = Any()
    private val nodes = HashMap<List<String>, Node>().apply {
        put(emptyList(), Node(isDirectory = true, data = ByteArray(0), modifiedAt = 0L))
    }

    init {
        require(batchSize > 0) { "batchSize must be positive" }
    }

    override suspend fun stat(path: StoragePath): FileEntry = synchronized(lock) {
        entry(path, node(path))
    }

    override fun list(path: StoragePath): Flow<List<FileEntry>> = flow {
        val batches = synchronized(lock) {
            val dir = node(path)
            if (!dir.isDirectory) throw StorageError.Io("Not a directory: $path")
            val depth = path.segments.size
            nodes.entries
                .filter { (key, _) -> key.size == depth + 1 && key.subList(0, depth) == path.segments }
                .map { (key, value) -> entry(path.child(key.last()), value) }
                .chunked(batchSize)
        }
        batches.forEach { emit(it) }
    }

    override suspend fun openRead(path: StoragePath, offset: Long): InputStream {
        require(offset >= 0) { "offset must not be negative" }
        if (offset > 0) requireCapability(Capability.RandomAccessRead, "openRead with offset")
        val data = synchronized(lock) {
            val node = node(path)
            if (node.isDirectory) throw StorageError.Io("Is a directory: $path")
            node.data.copyOf()
        }
        val start = offset.coerceAtMost(data.size.toLong()).toInt()
        return ByteArrayInputStream(data, start, data.size - start)
    }

    override suspend fun openWrite(path: StoragePath, mode: WriteMode): OutputStream {
        requireCapability(Capability.Write, "openWrite")
        synchronized(lock) {
            requireParentDirectory(path)
            val existing = nodes[path.segments]
            if (existing != null) {
                if (existing.isDirectory) throw StorageError.Io("Is a directory: $path")
                if (mode == WriteMode.CreateNew) throw StorageError.AlreadyExists(path)
            }
            nodes[path.segments] = Node(isDirectory = false, data = ByteArray(0), modifiedAt = clock())
        }
        return object : ByteArrayOutputStream() {
            private var closed = false

            override fun close() {
                if (closed) return
                closed = true
                synchronized(lock) {
                    nodes[path.segments]?.let {
                        it.data = toByteArray()
                        it.modifiedAt = clock()
                    }
                }
            }
        }
    }

    override suspend fun createDirectory(path: StoragePath) {
        requireCapability(Capability.Write, "createDirectory")
        synchronized(lock) {
            if (nodes.containsKey(path.segments)) throw StorageError.AlreadyExists(path)
            requireParentDirectory(path)
            nodes[path.segments] = Node(isDirectory = true, data = ByteArray(0), modifiedAt = clock())
        }
    }

    override suspend fun rename(path: StoragePath, newName: String): StoragePath {
        requireCapability(Capability.Rename, "rename")
        val target = (path.parent ?: throw IllegalArgumentException("Cannot rename the root")).child(newName)
        synchronized(lock) {
            node(path)
            if (nodes.containsKey(target.segments)) throw StorageError.AlreadyExists(target)
            moveSubtree(path.segments, target.segments)
        }
        return target
    }

    override suspend fun delete(path: StoragePath, recursive: Boolean) {
        requireCapability(Capability.Write, "delete")
        require(!path.isRoot) { "Cannot delete the root" }
        synchronized(lock) {
            val node = node(path)
            val descendants = nodes.keys.filter { it.size > path.segments.size && it.subList(0, path.segments.size) == path.segments }
            if (node.isDirectory && descendants.isNotEmpty() && !recursive) throw StorageError.DirectoryNotEmpty(path)
            descendants.forEach { nodes.remove(it) }
            nodes.remove(path.segments)
        }
    }

    override suspend fun move(source: StoragePath, destination: StoragePath) {
        requireCapability(Capability.ServerSideMove, "move")
        require(source != destination && !source.isAncestorOf(destination)) { "Cannot move into itself" }
        synchronized(lock) {
            node(source)
            requireParentDirectory(destination)
            if (nodes.containsKey(destination.segments)) throw StorageError.AlreadyExists(destination)
            moveSubtree(source.segments, destination.segments)
        }
    }

    override suspend fun copy(source: StoragePath, destination: StoragePath) {
        requireCapability(Capability.ServerSideCopy, "copy")
        require(source != destination && !source.isAncestorOf(destination)) { "Cannot copy into itself" }
        synchronized(lock) {
            node(source)
            requireParentDirectory(destination)
            if (nodes.containsKey(destination.segments)) throw StorageError.AlreadyExists(destination)
            val from = source.segments
            nodes.keys
                .filter { it.size >= from.size && it.subList(0, from.size) == from }
                .toList()
                .forEach { key -> nodes[destination.segments + key.drop(from.size)] = nodes.getValue(key).copy() }
        }
    }

    private fun node(path: StoragePath): Node {
        require(path.provider == id) { "Path belongs to another provider: $path" }
        return nodes[path.segments] ?: throw StorageError.NotFound(path)
    }

    private fun requireParentDirectory(path: StoragePath) {
        val parent = path.parent ?: return
        if (!node(parent).isDirectory) throw StorageError.NotFound(parent)
    }

    private fun moveSubtree(from: List<String>, to: List<String>) {
        val affected = nodes.keys.filter { it.size >= from.size && it.subList(0, from.size) == from }
        val moved = affected.map { it to nodes.getValue(it) }
        affected.forEach { nodes.remove(it) }
        moved.forEach { (key, value) -> nodes[to + key.drop(from.size)] = value }
    }

    private fun entry(path: StoragePath, node: Node) = FileEntry(
        path = path,
        kind = if (node.isDirectory) FileKind.Directory else FileKind.File,
        sizeBytes = if (node.isDirectory) null else node.data.size.toLong(),
        modifiedAtMillis = node.modifiedAt.takeIf { !path.isRoot },
    )

    companion object {
        val DEFAULT_CAPABILITIES: Set<Capability> = setOf(
            Capability.Write,
            Capability.Rename,
            Capability.ServerSideMove,
            Capability.ServerSideCopy,
            Capability.RandomAccessRead,
        )
    }
}
