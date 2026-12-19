package dev.nexora.core.operations

import dev.nexora.core.archive.ArchiveLimitException
import dev.nexora.core.archive.CorruptArchiveException
import dev.nexora.core.archive.UnsupportedArchiveException
import dev.nexora.core.archive.ZipCreator
import dev.nexora.core.archive.ZipExtractor
import dev.nexora.core.model.Capability
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext

/**
 * Виконує копіювання, переміщення й видалення між довільними провайдерами.
 *
 * Правила надійності (розділ 8.4 ТЗ):
 *  - одна помилка не зупиняє пакет: вона потрапляє в [OperationEvent.ItemFailed], решта триває;
 *  - дані пишуться у тимчасовий файл, перевіряються за розміром і лише потім стають результатом;
 *  - джерело переміщення видаляється тільки після успішної перевірки копії,
 *    каталог джерела видаляється лише якщо в ньому не було помилок і пропусків;
 *  - скасування прибирає тимчасові файли.
 */
class OperationEngine(
    private val providers: (ProviderId) -> StorageProvider?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val bufferSize: Int = 64 * 1024,
    private val progressStepBytes: Long = 256 * 1024,
) {
    init {
        require(bufferSize > 0) { "bufferSize must be positive" }
    }

    /**
     * Потік подій операції. Якщо вільного місця замало, потік завершується [StorageError.InsufficientSpace]
     * до початку копіювання. Скасування збирача скасовує операцію.
     */
    fun execute(operation: Operation): Flow<OperationEvent> = channelFlow {
        val run = Run(this)
        when (operation) {
            is Operation.Copy -> run.transfer(operation.sources, operation.destinationDir, operation.conflict, move = false)
            is Operation.Move -> run.transfer(operation.sources, operation.destinationDir, operation.conflict, move = true)
            is Operation.Delete -> run.delete(operation.paths, operation.recursive)
            is Operation.Compress -> run.compress(operation.sources, operation.destinationDir, operation.archiveName)
            is Operation.Extract -> run.extract(operation.archive, operation.destinationDir)
        }
        send(OperationEvent.Finished(run.result()))
    }

    private fun provider(id: ProviderId): StorageProvider =
        providers(id) ?: throw IllegalArgumentException("Unknown provider: $id")

    private class Item(val source: StoragePath, val relative: List<String>, val entry: FileEntry)

    private class Counter {
        var value = 0L
    }

    private inner class Run(private val out: SendChannel<OperationEvent>) {
        private var succeeded = 0
        private var skipped = 0
        private val failed = mutableListOf<Pair<StoragePath, Throwable>>()
        private val blocked = HashSet<StoragePath>()
        private var totalBytes = 0L
        private var totalFiles = 0
        private var doneBytes = 0L
        private var doneFiles = 0
        private var lastReported = 0L

        fun result() = OperationResult(succeeded, skipped, failed.toList())

        private fun block(path: StoragePath) {
            blocked += path
            var parent = path.parent
            while (parent != null) {
                blocked += parent
                parent = parent.parent
            }
        }

        private suspend fun fail(path: StoragePath, error: Throwable) {
            if (error is CancellationException) throw error
            block(path)
            failed += path to error
            out.send(OperationEvent.ItemFailed(path, error))
        }

        private suspend fun skip(path: StoragePath) {
            block(path)
            skipped++
            out.send(OperationEvent.ItemSkipped(path))
        }

        private suspend fun report(current: StoragePath?, force: Boolean = false) {
            if (force || doneBytes - lastReported >= progressStepBytes) {
                lastReported = doneBytes
                out.send(
                    OperationEvent.Progress(
                        OperationProgress(doneBytes, totalBytes, doneFiles, totalFiles, current),
                    ),
                )
            }
        }

        // ---- видалення ----

        suspend fun delete(paths: List<StoragePath>, recursive: Boolean) {
            totalFiles = paths.size
            for (path in paths) {
                try {
                    provider(path.provider).delete(path, recursive)
                    succeeded++
                } catch (e: StorageError) {
                    fail(path, e)
                }
                doneFiles++
                report(path, force = true)
            }
        }

        // ---- ZIP ----

        suspend fun compress(sources: List<StoragePath>, destinationDir: StoragePath, archiveName: String) {
            val destination = provider(destinationDir.provider)
            val creator = ZipCreator(bufferSize = bufferSize, io = io)
            val plan = try {
                creator.plan(providers, sources)
            } catch (e: StorageError) {
                fail(sources.firstOrNull() ?: destinationDir, e)
                return
            }
            plan.skipped.forEach { skip(it) }
            if (plan.items.isEmpty()) return

            totalFiles = plan.files
            totalBytes = plan.totalBytes
            // Стиснений архів майже ніколи не більший за вхідні дані, тож це безпечна верхня оцінка.
            val free = destination.freeSpaceBytes(destinationDir)
            if (free != null && totalBytes > free) throw StorageError.InsufficientSpace(destinationDir, totalBytes)

            val fileName = if (archiveName.endsWith(".zip", ignoreCase = true)) archiveName else "$archiveName.zip"
            val archive = try {
                availableName(destination, destinationDir, fileName, splitExtension = true)
            } catch (e: StorageError) {
                fail(destinationDir, e)
                return
            }
            try {
                creator.create(providers, plan, destination, archive) { processed ->
                    doneBytes = processed
                    report(archive)
                }
                succeeded += plan.files
                doneFiles = plan.files
                doneBytes = totalBytes
            } catch (e: CancellationException) {
                throw e
            } catch (e: StorageError) {
                fail(archive, e)
            } catch (e: IOException) {
                fail(archive, StorageError.Io(e.message ?: "I/O error", e))
            }
            report(archive, force = true)
        }

        suspend fun extract(archive: StoragePath, destinationDir: StoragePath) {
            val sourceProvider = provider(archive.provider)
            val destination = provider(destinationDir.provider)
            val entry = try {
                sourceProvider.stat(archive)
            } catch (e: StorageError) {
                fail(archive, e)
                return
            }
            if (entry.kind != FileKind.File) {
                fail(archive, StorageError.Io("Not a file: $archive"))
                return
            }
            totalBytes = entry.sizeBytes ?: 0L

            val folderName = archive.name.let { if (it.endsWith(".zip", ignoreCase = true) && it.length > 4) it.dropLast(4) else it }
            try {
                val folder = availableName(destination, destinationDir, folderName, splitExtension = false)
                val result = ZipExtractor(bufferSize = bufferSize, io = io)
                    .extract(sourceProvider, archive, ZipExtractor.ExtractTarget(destination, folder)) { consumed ->
                        doneBytes = consumed
                        report(archive)
                    }
                succeeded += result.files
                doneFiles = result.files
                result.failures.forEach { (_, error) -> fail(archive, error) }
                doneBytes = totalBytes
            } catch (e: CancellationException) {
                throw e
            } catch (e: StorageError) {
                fail(archive, e)
            } catch (e: ArchiveLimitException) {
                fail(archive, e)
            } catch (e: CorruptArchiveException) {
                fail(archive, e)
            } catch (e: UnsupportedArchiveException) {
                fail(archive, e)
            } catch (e: IOException) {
                fail(archive, StorageError.Io(e.message ?: "I/O error", e))
            }
            report(archive, force = true)
        }

        // ---- копіювання та переміщення ----

        suspend fun transfer(sources: List<StoragePath>, destinationDir: StoragePath, conflict: ConflictPolicy, move: Boolean) {
            val destination = provider(destinationDir.provider)
            val plans = LinkedHashMap<StoragePath, List<Item>>()
            for (source in sources) {
                if (source == destinationDir || source.isAncestorOf(destinationDir)) {
                    fail(source, IllegalArgumentException("Cannot place $source into itself"))
                    continue
                }
                if (move && source.parent == destinationDir) {
                    skip(source)
                    continue
                }
                plan(provider(source.provider), source)?.let { plans[source] = it }
            }

            plans.values.flatten().filter { it.entry.kind == FileKind.File }.forEach {
                totalFiles++
                totalBytes += it.entry.sizeBytes ?: 0L
            }

            val needsSpace = !move || plans.keys.any { fastMovePossible(it, destinationDir) == null }
            if (needsSpace && totalBytes > 0) {
                val free = destination.freeSpaceBytes(destinationDir)
                if (free != null && totalBytes > free) throw StorageError.InsufficientSpace(destinationDir, totalBytes)
            }

            for ((source, items) in plans) {
                transferOne(source, items, destinationDir, conflict, move)
            }
            report(null, force = true)
        }

        private suspend fun plan(provider: StorageProvider, root: StoragePath): List<Item>? {
            val rootEntry = try {
                provider.stat(root)
            } catch (e: StorageError) {
                fail(root, e)
                return null
            }
            val items = mutableListOf(Item(root, emptyList(), rootEntry))
            if (rootEntry.kind == FileKind.Directory) collect(provider, root, emptyList(), items)
            return items
        }

        private suspend fun collect(provider: StorageProvider, dir: StoragePath, relative: List<String>, items: MutableList<Item>) {
            val children = try {
                provider.list(dir).toList().flatten()
            } catch (e: StorageError) {
                fail(dir, e)
                return
            }
            for (child in children.sortedBy { it.name }) {
                val rel = relative + child.name
                items += Item(child.path, rel, child)
                if (child.kind == FileKind.Directory) collect(provider, child.path, rel, items)
            }
        }

        /** Повертає шлях призначення, якщо переміщення можна виконати власною операцією провайдера. */
        private suspend fun fastMovePossible(source: StoragePath, destinationDir: StoragePath): StoragePath? {
            if (source.provider != destinationDir.provider) return null
            val p = provider(source.provider)
            if (Capability.ServerSideMove !in p.capabilities) return null
            val target = destinationDir.child(source.name)
            return if (statOrNull(p, target) == null) target else null
        }

        private suspend fun transferOne(
            source: StoragePath,
            items: List<Item>,
            destinationDir: StoragePath,
            conflict: ConflictPolicy,
            move: Boolean,
        ) {
            val sourceProvider = provider(source.provider)
            val destination = provider(destinationDir.provider)
            val top = items.first()

            if (move) {
                val fast = fastMovePossible(source, destinationDir)
                if (fast != null) {
                    try {
                        sourceProvider.move(source, fast)
                        items.filter { it.entry.kind == FileKind.File }.forEach {
                            succeeded++
                            doneFiles++
                            doneBytes += it.entry.sizeBytes ?: 0L
                        }
                        report(source, force = true)
                        return
                    } catch (e: StorageError) {
                        // власне переміщення не вдалося (наприклад, інший розділ): переходимо до копіювання
                    }
                }
            }

            var target = destinationDir.child(source.name)
            try {
                val existing = statOrNull(destination, target)
                if (existing != null) {
                    val sameKind = (existing.kind == FileKind.Directory) == (top.entry.kind == FileKind.Directory)
                    if (!sameKind) {
                        fail(source, StorageError.Io("Type mismatch at $target"))
                        return
                    }
                    if (top.entry.kind != FileKind.Directory || conflict == ConflictPolicy.KeepBoth) {
                        if (target == source) {
                            if (conflict != ConflictPolicy.KeepBoth) {
                                fail(source, StorageError.AlreadyExists(target))
                                return
                            }
                        }
                        when (conflict) {
                            ConflictPolicy.Fail -> {
                                fail(source, StorageError.AlreadyExists(target))
                                return
                            }
                            ConflictPolicy.Skip -> {
                                items.filter { it.entry.kind == FileKind.File }.forEach {
                                    doneFiles++
                                    doneBytes += it.entry.sizeBytes ?: 0L
                                }
                                skip(source)
                                return
                            }
                            ConflictPolicy.Overwrite -> Unit
                            ConflictPolicy.KeepBoth ->
                                target = uniqueName(destination, destinationDir, source.name, splitExtension = top.entry.kind != FileKind.Directory)
                        }
                    }
                }
            } catch (e: StorageError) {
                fail(source, e)
                return
            }

            for (item in items) {
                val destinationPath = target.resolve(*item.relative.toTypedArray())
                when (item.entry.kind) {
                    FileKind.Directory -> ensureDirectory(destination, destinationPath, item.source)
                    FileKind.File -> copyFile(sourceProvider, destination, item, destinationPath, conflict, move)
                    else -> skip(item.source)
                }
            }

            if (move) {
                for (item in items.asReversed()) {
                    if (item.entry.kind == FileKind.Directory && item.source !in blocked) {
                        try {
                            sourceProvider.delete(item.source, recursive = false)
                        } catch (e: StorageError) {
                            fail(item.source, e)
                        }
                    }
                }
            }
        }

        private suspend fun ensureDirectory(destination: StorageProvider, path: StoragePath, source: StoragePath) {
            try {
                destination.createDirectory(path)
            } catch (e: StorageError.AlreadyExists) {
                try {
                    if (destination.stat(path).kind != FileKind.Directory) fail(source, StorageError.Io("Not a directory: $path"))
                } catch (inner: StorageError) {
                    fail(source, inner)
                }
            } catch (e: StorageError) {
                fail(source, e)
            }
        }

        private suspend fun copyFile(
            sourceProvider: StorageProvider,
            destination: StorageProvider,
            item: Item,
            destinationPath: StoragePath,
            conflict: ConflictPolicy,
            move: Boolean,
        ) {
            val size = item.entry.sizeBytes ?: 0L
            val counted = Counter()
            try {
                var mode = WriteMode.CreateNew
                var finalPath = destinationPath
                val existing = statOrNull(destination, destinationPath)
                if (existing != null) {
                    if (existing.kind != FileKind.File) {
                        fail(item.source, StorageError.Io("Cannot replace a directory with a file: $destinationPath"))
                        return
                    }
                    when (conflict) {
                        ConflictPolicy.Fail -> {
                            fail(item.source, StorageError.AlreadyExists(destinationPath))
                            return
                        }
                        ConflictPolicy.Skip -> {
                            doneFiles++
                            doneBytes += size
                            skip(item.source)
                            return
                        }
                        ConflictPolicy.Overwrite -> mode = WriteMode.Overwrite
                        ConflictPolicy.KeepBoth ->
                            finalPath = uniqueName(destination, destinationPath.parent ?: destinationPath, destinationPath.name, splitExtension = true)
                    }
                }
                copyStream(sourceProvider, item.source, destination, finalPath, mode, counted)
                succeeded++
                doneFiles++
                report(item.source)
                if (move) {
                    try {
                        sourceProvider.delete(item.source)
                    } catch (e: StorageError) {
                        fail(item.source, e) // копія є, але джерело не видалено
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: StorageError) {
                doneBytes += (size - counted.value).coerceAtLeast(0L)
                fail(item.source, e)
            } catch (e: IOException) {
                doneBytes += (size - counted.value).coerceAtLeast(0L)
                fail(item.source, StorageError.Io(e.message ?: "I/O error", e))
            }
        }

        /** Копіює вміст у тимчасовий файл, перевіряє розмір і лише тоді робить його результатом. */
        private suspend fun copyStream(
            sourceProvider: StorageProvider,
            source: StoragePath,
            destination: StorageProvider,
            target: StoragePath,
            mode: WriteMode,
            counted: Counter,
        ) {
            val parent = target.parent ?: throw StorageError.Io("Invalid destination: $target")
            val useTemp = Capability.Rename in destination.capabilities
            val writePath = if (useTemp) parent.child(PART_PREFIX + UUID.randomUUID()) else target
            val writeMode = if (useTemp) WriteMode.CreateNew else mode
            var committed = false
            try {
                var copied = 0L
                sourceProvider.openRead(source).use { input ->
                    destination.openWrite(writePath, writeMode).use { output ->
                        withContext(io) {
                            val buffer = ByteArray(bufferSize)
                            while (true) {
                                ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                copied += read
                                counted.value += read
                                doneBytes += read
                                report(source)
                            }
                            output.flush()
                        }
                    }
                }
                val written = destination.stat(writePath).sizeBytes
                if (written != null && written != copied) {
                    throw StorageError.Io("Size mismatch for $target: copied $copied bytes, destination has $written")
                }
                if (useTemp) {
                    if (mode == WriteMode.Overwrite) {
                        try {
                            destination.delete(target)
                        } catch (e: StorageError.NotFound) {
                            // цілі вже немає: нічого видаляти
                        }
                    }
                    destination.rename(writePath, target.name)
                }
                committed = true
            } finally {
                if (!committed) {
                    withContext(NonCancellable) {
                        try {
                            destination.delete(writePath)
                        } catch (e: Exception) {
                            // тимчасовий файл міг не створитися
                        }
                    }
                }
            }
        }

        private suspend fun statOrNull(provider: StorageProvider, path: StoragePath): FileEntry? =
            try {
                provider.stat(path)
            } catch (e: StorageError.NotFound) {
                null
            }

        /** Повертає саме [name], якщо воно вільне, інакше перше вільне `назва (n)`. */
        private suspend fun availableName(provider: StorageProvider, dir: StoragePath, name: String, splitExtension: Boolean): StoragePath {
            val plain = dir.child(name)
            return if (statOrNull(provider, plain) == null) plain else uniqueName(provider, dir, name, splitExtension)
        }

        private suspend fun uniqueName(provider: StorageProvider, dir: StoragePath, name: String, splitExtension: Boolean): StoragePath {
            val dot = name.lastIndexOf('.')
            val (stem, extension) = if (splitExtension && dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
            var index = 1
            while (true) {
                val candidate = dir.child("$stem ($index)$extension")
                if (statOrNull(provider, candidate) == null) return candidate
                index++
            }
        }
    }

    companion object {
        /** Префікс тимчасових файлів копіювання. */
        const val PART_PREFIX = ".nexora-part-"
    }
}
