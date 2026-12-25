package dev.nexora.data.saf

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Підробний бекенд SAF у пам'яті, що відтворює особливості системи:
 * тихе автоперейменування під час створення, непрозорі ідентифікатори, що можуть змінюватися.
 */
class FakeSafBackend(
    private val renameChangesIds: Boolean = true,
    private val batchSize: Int = 2,
) : SafBackend {
    private class Node(var id: String, var name: String, var parent: Node?, val isDirectory: Boolean) {
        var data: ByteArray = ByteArray(0)
        var modified: Long = 1_000
    }

    private var counter = 0
    private val root = Node("root", "", null, isDirectory = true)
    private val byId = LinkedHashMap<String, Node>().apply { put("root", root) }

    override val rootDocumentId: String = "root"

    var childrenCalls = 0
        private set
    var moveSupported = true
    var denyAll = false

    private fun check() {
        if (denyAll) throw SafBackendException.AccessDenied()
    }

    private fun node(id: String): Node = byId[id] ?: throw SafBackendException.NotFound()

    private fun Node.toDocument() = SafDocument(
        id = id,
        name = name,
        mimeType = if (isDirectory) SafBackend.DIRECTORY_MIME_TYPE else "application/octet-stream",
        sizeBytes = if (isDirectory) null else data.size.toLong(),
        modifiedAtMillis = modified,
    )

    private fun newId() = "d${++counter}"

    private fun descendants(parent: Node): List<Node> =
        byId.values.filter { it.parent === parent }.flatMap { listOf(it) + descendants(it) }

    private fun reid(target: Node) {
        (listOf(target) + descendants(target)).forEach { item ->
            byId.remove(item.id)
            item.id = newId()
            byId[item.id] = item
        }
    }

    /** Система дає нові ідентифікатори всім документам (наприклад, після перемонтування носія). */
    fun regenerateIds() {
        byId.values.filter { it !== root }.toList().forEach { item ->
            byId.remove(item.id)
            item.id = newId()
            byId[item.id] = item
        }
    }

    /** Додає документ із назвою, яку Nexora не може показати. */
    fun addForeign(name: String) {
        val item = Node(newId(), name, root, isDirectory = false)
        byId[item.id] = item
    }

    override suspend fun stat(documentId: String): SafDocument? {
        check()
        return byId[documentId]?.toDocument()
    }

    override fun children(documentId: String): Flow<List<SafDocument>> = flow {
        check()
        childrenCalls++
        val parent = node(documentId)
        if (!parent.isDirectory) throw SafBackendException.Io("Not a directory")
        byId.values.filter { it.parent === parent }.map { it.toDocument() }.chunked(batchSize).forEach { emit(it) }
    }

    private fun freeName(parent: Node, name: String): String {
        val taken = byId.values.filter { it.parent === parent }.map { it.name }.toSet()
        if (name !in taken) return name
        val dot = name.lastIndexOf('.')
        val (stem, extension) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        var index = 1
        while ("$stem ($index)$extension" in taken) index++
        return "$stem ($index)$extension"
    }

    private fun create(parentId: String, name: String, directory: Boolean): SafDocument {
        check()
        val parent = node(parentId)
        if (!parent.isDirectory) throw SafBackendException.Io("Not a directory")
        val item = Node(newId(), freeName(parent, name), parent, directory)
        byId[item.id] = item
        return item.toDocument()
    }

    override suspend fun createFile(parentId: String, name: String, mimeType: String) = create(parentId, name, directory = false)

    override suspend fun createDirectory(parentId: String, name: String) = create(parentId, name, directory = true)

    override suspend fun openRead(documentId: String, offset: Long): InputStream {
        check()
        val data = node(documentId).data
        val start = offset.coerceAtMost(data.size.toLong()).toInt()
        return ByteArrayInputStream(data, start, data.size - start)
    }

    override suspend fun openWrite(documentId: String, truncate: Boolean): OutputStream {
        check()
        val item = node(documentId)
        if (truncate) item.data = ByteArray(0)
        return object : ByteArrayOutputStream() {
            override fun close() {
                super.close()
                byId[item.id]?.let {
                    it.data = toByteArray()
                    it.modified += 1
                }
            }
        }
    }

    override suspend fun delete(documentId: String) {
        check()
        val item = node(documentId)
        (descendants(item) + item).forEach { byId.remove(it.id) }
    }

    override suspend fun rename(documentId: String, newName: String): SafDocument {
        check()
        val item = node(documentId)
        item.name = newName
        if (renameChangesIds) reid(item)
        return item.toDocument()
    }

    override suspend fun move(documentId: String, sourceParentId: String, targetParentId: String): SafDocument {
        check()
        if (!moveSupported) throw SafBackendException.Unsupported("move")
        val item = node(documentId)
        item.parent = node(targetParentId)
        if (renameChangesIds) reid(item)
        return item.toDocument()
    }
}
