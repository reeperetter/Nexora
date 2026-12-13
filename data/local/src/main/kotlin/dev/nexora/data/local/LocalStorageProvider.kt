package dev.nexora.data.local

import dev.nexora.core.model.Capability
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLConnection
import java.nio.channels.Channels
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Провайдер локальної файлової системи на `java.nio.file` (доступний з Android 8.0).
 *
 * Шляхи [StoragePath] відображаються на каталог [rootDir]. Сегменти вже перевірені типом
 * [StoragePath], тому лексично вийти за межі [rootDir] неможливо. Символьні посилання
 * не розкриваються: вони повертаються як [FileKind.Symlink].
 * Весь ввід-вивід виконується на [io].
 */
class LocalStorageProvider(
    rootDir: Path,
    override val id: ProviderId = ProviderId("local"),
    private val listBatchSize: Int = 256,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : StorageProvider {

    override val capabilities: Set<Capability> = setOf(
        Capability.Write,
        Capability.Rename,
        Capability.ServerSideMove,
        Capability.ServerSideCopy,
        Capability.RandomAccessRead,
        Capability.Symlinks,
        Capability.FreeSpaceQuery,
    )

    private val base: Path = rootDir.toAbsolutePath().normalize()

    init {
        require(listBatchSize > 0) { "listBatchSize must be positive" }
    }

    override suspend fun stat(path: StoragePath): FileEntry = withContext(io) {
        mapped(path) { entryFor(path) }
    }

    override fun list(path: StoragePath): Flow<List<FileEntry>> = flow {
        val dir = native(path)
        val stream = mapped(path) { Files.newDirectoryStream(dir) }
        stream.use { directory ->
            val iterator = directory.iterator()
            val batch = ArrayList<FileEntry>(listBatchSize)
            while (true) {
                val child = try {
                    if (iterator.hasNext()) iterator.next() else null
                } catch (e: DirectoryIteratorException) {
                    throw translate(e.cause ?: e, arrayOf(path))
                } ?: break
                val entry = try {
                    entryFor(path.child(child.fileName.toString()))
                } catch (e: StorageError.NotFound) {
                    continue // елемент зник між читанням каталогу й запитом атрибутів
                } catch (e: IOException) {
                    throw translate(e, arrayOf(path))
                }
                batch += entry
                if (batch.size >= listBatchSize) {
                    emit(batch.toList())
                    batch.clear()
                }
            }
            if (batch.isNotEmpty()) emit(batch.toList())
        }
    }.flowOn(io)

    override suspend fun openRead(path: StoragePath, offset: Long): InputStream {
        require(offset >= 0) { "offset must not be negative" }
        return withContext(io) {
            mapped(path) {
                val channel = Files.newByteChannel(native(path), StandardOpenOption.READ)
                try {
                    if (offset > 0) channel.position(offset)
                    Channels.newInputStream(channel)
                } catch (e: Throwable) {
                    channel.close()
                    throw e
                }
            }
        }
    }

    override suspend fun openWrite(path: StoragePath, mode: WriteMode): OutputStream = withContext(io) {
        val options = when (mode) {
            WriteMode.CreateNew -> arrayOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            WriteMode.Overwrite -> arrayOf(
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
            )
        }
        mapped(path) { Files.newOutputStream(native(path), *options) }
    }

    override suspend fun createDirectory(path: StoragePath) {
        withContext(io) { mapped(path) { Files.createDirectory(native(path)) } }
    }

    override suspend fun rename(path: StoragePath, newName: String): StoragePath {
        val target = (path.parent ?: throw IllegalArgumentException("Cannot rename the root")).child(newName)
        withContext(io) { mapped(path, target) { Files.move(native(path), native(target)) } }
        return target
    }

    override suspend fun delete(path: StoragePath, recursive: Boolean) {
        require(!path.isRoot) { "Cannot delete the root" }
        withContext(io) {
            mapped(path) {
                val target = native(path)
                val attributes = Files.readAttributes(target, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                if (recursive && attributes.isDirectory) {
                    Files.walkFileTree(
                        target,
                        object : SimpleFileVisitor<Path>() {
                            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                                Files.delete(file)
                                return FileVisitResult.CONTINUE
                            }

                            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                                if (exc != null) throw exc
                                Files.delete(dir)
                                return FileVisitResult.CONTINUE
                            }
                        },
                    )
                } else {
                    Files.delete(target)
                }
            }
        }
    }

    override suspend fun move(source: StoragePath, destination: StoragePath) {
        require(source != destination && !source.isAncestorOf(destination)) { "Cannot move into itself" }
        withContext(io) { mapped(source, destination) { Files.move(native(source), native(destination)) } }
    }

    override suspend fun copy(source: StoragePath, destination: StoragePath) {
        require(source != destination && !source.isAncestorOf(destination)) { "Cannot copy into itself" }
        withContext(io) {
            mapped(source, destination) {
                val from = native(source)
                val to = native(destination)
                val attributes = Files.readAttributes(from, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                if (attributes.isDirectory) {
                    Files.walkFileTree(
                        from,
                        object : SimpleFileVisitor<Path>() {
                            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                                Files.createDirectory(to.resolve(from.relativize(dir).toString()))
                                return FileVisitResult.CONTINUE
                            }

                            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                                Files.copy(file, to.resolve(from.relativize(file).toString()), LinkOption.NOFOLLOW_LINKS)
                                return FileVisitResult.CONTINUE
                            }
                        },
                    )
                } else {
                    Files.copy(from, to, LinkOption.NOFOLLOW_LINKS)
                }
            }
        }
    }

    override suspend fun freeSpaceBytes(path: StoragePath): Long? = withContext(io) {
        mapped(path) { Files.getFileStore(native(path)).usableSpace }
    }

    /** Шлях у файловій системі пристрою для [path]; потрібен, щоб передати файл іншому застосунку. */
    fun nativePath(path: StoragePath): Path = native(path)

    private fun native(path: StoragePath): Path {
        require(path.provider == id) { "Path belongs to another provider: $path" }
        return path.segments.fold(base) { current, segment -> current.resolve(segment) }
    }

    private fun entryFor(path: StoragePath): FileEntry {
        val file = native(path)
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        val kind = when {
            attributes.isSymbolicLink -> FileKind.Symlink
            attributes.isDirectory -> FileKind.Directory
            attributes.isRegularFile -> FileKind.File
            else -> FileKind.Other
        }
        return FileEntry(
            path = path,
            kind = kind,
            sizeBytes = if (kind == FileKind.File) attributes.size() else null,
            modifiedAtMillis = attributes.lastModifiedTime().toMillis(),
            mimeType = if (kind == FileKind.File) URLConnection.guessContentTypeFromName(path.name) else null,
            symlinkTarget = if (kind == FileKind.Symlink) Files.readSymbolicLink(file).toString() else null,
        )
    }

    /** Виконує [block] і перетворює ввід-вивідні помилки на [StorageError]; [paths] — кандидати на винуватця. */
    private inline fun <T> mapped(vararg paths: StoragePath, block: () -> T): T = try {
        block()
    } catch (e: StorageError) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        throw translate(e, paths)
    }

    private fun translate(e: Throwable, candidates: Array<out StoragePath>): StorageError {
        val culprit = candidates.firstOrNull { candidate ->
            e is FileSystemException && e.file != null && native(candidate).toString() == e.file
        } ?: candidates.first()
        return when (e) {
            is NoSuchFileException -> StorageError.NotFound(culprit, e)
            is FileAlreadyExistsException -> StorageError.AlreadyExists(culprit, e)
            is DirectoryNotEmptyException -> StorageError.DirectoryNotEmpty(culprit, e)
            is AccessDeniedException -> StorageError.AccessDenied(culprit, e)
            is NotDirectoryException -> StorageError.Io("Not a directory: $culprit", e)
            is FileSystemException ->
                if (e.reason?.contains("No space left", ignoreCase = true) == true) {
                    StorageError.InsufficientSpace(culprit, cause = e)
                } else {
                    StorageError.Io(e.message ?: "I/O error at $culprit", e)
                }
            else -> StorageError.Io(e.message ?: "I/O error at $culprit", e)
        }
    }
}
