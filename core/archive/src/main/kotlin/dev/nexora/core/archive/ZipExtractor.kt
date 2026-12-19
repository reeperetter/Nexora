package dev.nexora.core.archive

import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Ліміти проти Zip Bomb (розділ 9.5 ТЗ). */
data class ExtractLimits(
    val maxEntries: Int = 100_000,
    val maxTotalBytes: Long = 32L * 1024 * 1024 * 1024,
    /** Максимальне відношення розпакованого обсягу до прочитаного стиснутого. */
    val maxRatio: Long = 1000,
    /** Відношення перевіряється лише після цього обсягу, щоб не хибно спрацьовувати на малих файлах. */
    val ratioCheckAfterBytes: Long = 64L * 1024 * 1024,
)

data class ExtractResult(
    val files: Int,
    val bytes: Long,
    /** Записи, які не вдалося розпакувати, з причиною; решта архіву розпакована. */
    val failures: List<Pair<String, Throwable>>,
)

/**
 * Потокове розпакування ZIP із довільного провайдера в довільний (розділ 9 ТЗ).
 *
 * Створює каталог [ExtractTarget.root] (його ще не має бути) і пише всередину лише по безпечних
 * шляхах. Фатальні проблеми (перевищено ліміти, пошкоджений архів, немає місця, скасування)
 * зупиняють розпакування й видаляють усе, що встигло з'явитися.
 */
class ZipExtractor(
    private val limits: ExtractLimits = ExtractLimits(),
    private val bufferSize: Int = 64 * 1024,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    class ExtractTarget(val provider: StorageProvider, val root: StoragePath)

    /**
     * [onProgress] отримує обсяг уже прочитаного стиснутого вмісту архіву (для індикатора виконання).
     */
    suspend fun extract(
        source: StorageProvider,
        archive: StoragePath,
        target: ExtractTarget,
        onProgress: suspend (consumedBytes: Long) -> Unit = {},
    ): ExtractResult {
        target.provider.createDirectory(target.root)
        try {
            return withContext(io) { run(source, archive, target, onProgress) }
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                try {
                    target.provider.delete(target.root, recursive = true)
                } catch (cleanup: Exception) {
                    // каталог міг не встигнути з'явитися
                }
            }
            throw e
        }
    }

    private suspend fun run(
        source: StorageProvider,
        archive: StoragePath,
        target: ExtractTarget,
        onProgress: suspend (Long) -> Unit,
    ): ExtractResult {
        val known = HashSet<List<String>>().apply { add(emptyList()) }
        val failures = mutableListOf<Pair<String, Throwable>>()
        var files = 0
        var bytes = 0L
        var entries = 0
        val buffer = ByteArray(bufferSize)

        source.openRead(archive).use { rawStream ->
            // Файл без підпису ZIP інакше виглядав би порожнім архівом, а не помилкою.
            val raw = PushbackInputStream(rawStream, SIGNATURE_SIZE)
            requireZipSignature(raw)
            val counting = CountingInputStream(raw)
            ZipInputStream(counting).use { zip ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = try {
                        zip.nextEntry
                    } catch (e: ZipException) {
                        throw classify(e)
                    } catch (e: IOException) {
                        throw CorruptArchiveException(e)
                    } ?: break
                    entries++
                    if (entries > limits.maxEntries) throw ArchiveLimitException("The archive has more than ${limits.maxEntries} entries")

                    val name = parseZipEntryName(entry.name)
                    if (name is ZipEntryName.Rejected) {
                        failures += entry.name to UnsafeEntryException(entry.name, name.reason)
                        continue
                    }
                    name as ZipEntryName.Valid

                    try {
                        if (name.isDirectory || entry.isDirectory) {
                            ensureDirectories(target, name.segments, known)
                        } else {
                            ensureDirectories(target, name.segments.dropLast(1), known)
                            val destination = target.root.resolve(*name.segments.toTypedArray())
                            target.provider.openWrite(destination, WriteMode.CreateNew).use { output ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = try {
                                        zip.read(buffer)
                                    } catch (e: ZipException) {
                                        throw classify(e)
                                    } catch (e: IOException) {
                                        throw CorruptArchiveException(e)
                                    }
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                    bytes += read
                                    checkLimits(bytes, counting.count)
                                    onProgress(counting.count)
                                }
                            }
                            files++
                        }
                    } catch (e: StorageError.InsufficientSpace) {
                        throw e
                    } catch (e: StorageError) {
                        failures += entry.name to e
                    }
                }
            }
            onProgress(counting.count)
        }
        return ExtractResult(files, bytes, failures)
    }

    private fun requireZipSignature(stream: PushbackInputStream) {
        val head = ByteArray(SIGNATURE_SIZE)
        var read = 0
        while (read < head.size) {
            val n = try {
                stream.read(head, read, head.size - read)
            } catch (e: IOException) {
                throw CorruptArchiveException(e)
            }
            if (n < 0) break
            read += n
        }
        stream.unread(head, 0, read)
        val isZip = read == head.size && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            ((head[2] == 3.toByte() && head[3] == 4.toByte()) || // запис файлу
                (head[2] == 5.toByte() && head[3] == 6.toByte()) || // порожній архів
                (head[2] == 7.toByte() && head[3] == 8.toByte())) // позначка розділеного архіву
        if (!isZip) throw CorruptArchiveException(null)
    }

    private fun checkLimits(bytes: Long, consumed: Long) {
        if (bytes > limits.maxTotalBytes) throw ArchiveLimitException("The unpacked size exceeds ${limits.maxTotalBytes} bytes")
        if (bytes > limits.ratioCheckAfterBytes && bytes / maxOf(consumed, 1L) > limits.maxRatio) {
            throw ArchiveLimitException("The compression ratio is suspiciously high")
        }
    }

    private fun classify(e: ZipException): Exception =
        if (e.message?.contains("encrypted", ignoreCase = true) == true) {
            UnsupportedArchiveException("Encrypted archives are not supported yet")
        } else {
            CorruptArchiveException(e)
        }

    private suspend fun ensureDirectories(target: ExtractTarget, segments: List<String>, known: MutableSet<List<String>>) {
        for (depth in 1..segments.size) {
            val prefix = segments.subList(0, depth).toList()
            if (!known.add(prefix)) continue
            try {
                target.provider.createDirectory(target.root.resolve(*prefix.toTypedArray()))
            } catch (e: StorageError.AlreadyExists) {
                // каталог уже є (наприклад, запис каталогу йшов після файлів): це нормально
            }
        }
    }

    private companion object {
        const val SIGNATURE_SIZE = 4
    }

    private class CountingInputStream(inner: InputStream) : FilterInputStream(inner) {
        var count = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count += it }

        override fun skip(n: Long): Long = super.skip(n).also { count += it }
    }
}
