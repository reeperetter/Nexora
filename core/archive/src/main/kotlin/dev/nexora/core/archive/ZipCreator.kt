package dev.nexora.core.archive

import dev.nexora.core.model.Capability
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext

/** Один запис майбутнього архіву. */
class ZipItem(val source: StoragePath, val entryName: String, val kind: FileKind, val sizeBytes: Long, val modifiedAtMillis: Long?)

/** План архіву: що саме буде записано й скільки це займе до стиснення. */
class ZipPlan(val items: List<ZipItem>, val skipped: List<StoragePath>) {
    val files: Int get() = items.count { it.kind == FileKind.File }
    val totalBytes: Long get() = items.filter { it.kind == FileKind.File }.sumOf { it.sizeBytes }
}

/**
 * Створює ZIP із файлів і папок довільних провайдерів (розділ 9.3 ТЗ).
 *
 * Архів спершу пишеться у тимчасовий файл і лише після успіху стає результатом; скасування чи помилка
 * його прибирають. Порожні папки зберігаються. Символьні посилання й особливі файли пропускаються.
 */
class ZipCreator(
    private val level: Int = Deflater.DEFAULT_COMPRESSION,
    private val bufferSize: Int = 64 * 1024,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Збирає перелік записів. Однакові імена верхнього рівня з різних каталогів отримують суфікс `(n)`. */
    suspend fun plan(providers: (ProviderId) -> StorageProvider?, sources: List<StoragePath>): ZipPlan {
        val items = mutableListOf<ZipItem>()
        val skipped = mutableListOf<StoragePath>()
        val usedTopLevel = HashSet<String>()
        for (source in sources) {
            val provider = providers(source.provider) ?: throw IllegalArgumentException("Unknown provider: ${source.provider}")
            val entry = provider.stat(source)
            if (entry.kind != FileKind.File && entry.kind != FileKind.Directory) {
                skipped += source
                continue
            }
            val top = uniqueTopLevel(entry.name, usedTopLevel)
            collect(provider, entry, top, items, skipped)
        }
        return ZipPlan(items, skipped)
    }

    private suspend fun collect(
        provider: StorageProvider,
        entry: FileEntry,
        entryName: String,
        items: MutableList<ZipItem>,
        skipped: MutableList<StoragePath>,
    ) {
        when (entry.kind) {
            FileKind.File -> items += ZipItem(entry.path, entryName, FileKind.File, entry.sizeBytes ?: 0L, entry.modifiedAtMillis)
            FileKind.Directory -> {
                items += ZipItem(entry.path, "$entryName/", FileKind.Directory, 0L, entry.modifiedAtMillis)
                for (child in provider.list(entry.path).toList().flatten().sortedBy { it.name }) {
                    collect(provider, child, "$entryName/${child.name}", items, skipped)
                }
            }
            else -> skipped += entry.path
        }
    }

    private fun uniqueTopLevel(name: String, used: MutableSet<String>): String {
        if (used.add(name)) return name
        val dot = name.lastIndexOf('.')
        val (stem, extension) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        var index = 1
        while (true) {
            val candidate = "$stem ($index)$extension"
            if (used.add(candidate)) return candidate
            index++
        }
    }

    /**
     * Записує [plan] в [archive] на [target]. [onProgress] отримує обсяг уже записаних вхідних даних.
     * Архів не повинен існувати: інакше буде [StorageError.AlreadyExists].
     */
    suspend fun create(
        providers: (ProviderId) -> StorageProvider?,
        plan: ZipPlan,
        target: StorageProvider,
        archive: StoragePath,
        onProgress: suspend (processedBytes: Long) -> Unit = {},
    ) {
        val parent = archive.parent ?: throw IllegalArgumentException("Invalid archive path: $archive")
        val useTemp = Capability.Rename in target.capabilities
        val writePath = if (useTemp) parent.child(PART_PREFIX + UUID.randomUUID()) else archive
        var committed = false
        try {
            withContext(io) {
                target.openWrite(writePath, WriteMode.CreateNew).use { raw ->
                    ZipOutputStream(raw).use { zip ->
                        zip.setLevel(level)
                        val buffer = ByteArray(bufferSize)
                        var processed = 0L
                        for (item in plan.items) {
                            ensureActive()
                            val zipEntry = ZipEntry(item.entryName)
                            item.modifiedAtMillis?.let { zipEntry.time = it }
                            zip.putNextEntry(zipEntry)
                            if (item.kind == FileKind.File) {
                                val provider = providers(item.source.provider)
                                    ?: throw IllegalArgumentException("Unknown provider: ${item.source.provider}")
                                provider.openRead(item.source).use { input ->
                                    while (true) {
                                        ensureActive()
                                        val read = input.read(buffer)
                                        if (read < 0) break
                                        zip.write(buffer, 0, read)
                                        processed += read
                                        onProgress(processed)
                                    }
                                }
                            }
                            zip.closeEntry()
                        }
                    }
                }
            }
            if (useTemp) target.rename(writePath, archive.name)
            committed = true
        } finally {
            if (!committed) {
                withContext(NonCancellable) {
                    try {
                        target.delete(writePath)
                    } catch (e: Exception) {
                        // тимчасовий файл міг не створитися
                    }
                }
            }
        }
    }

    companion object {
        const val PART_PREFIX = ".nexora-part-"
    }
}
