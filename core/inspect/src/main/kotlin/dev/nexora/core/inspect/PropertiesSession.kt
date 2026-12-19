package dev.nexora.core.inspect

import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.StorageError
import dev.nexora.core.storage.StorageProvider
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Стан екрана властивостей одного об'єкта (розділ 6.2 ТЗ). */
data class PropertiesState(
    val entry: FileEntry,
    /** Для папок: підсумок за вмістом; змінюється, поки йде обхід. */
    val folder: FolderStats? = null,
    val folderDone: Boolean = false,
    val checksums: Map<HashAlgorithm, String> = emptyMap(),
    val checksumRunning: Boolean = false,
    /** Частка прочитаного файлу від 0 до 1 під час обчислення контрольних сум; `null`, якщо розмір невідомий. */
    val checksumProgress: Float? = null,
    val checksumError: Throwable? = null,
)

/**
 * Обчислення для екрана властивостей: розмір папки рахується одразу й поступово,
 * контрольні суми файлу (усі разом за один прохід) лише на запит. Усе скасовується через [close].
 */
class PropertiesSession(
    private val provider: StorageProvider,
    val entry: FileEntry,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutable = MutableStateFlow(PropertiesState(entry))
    val state: StateFlow<PropertiesState> = mutable.asStateFlow()

    private var folderJob: Job? = null
    private var checksumJob: Job? = null

    init {
        if (entry.kind == FileKind.Directory) {
            folderJob = scope.launch {
                provider.measure(entry.path).collect { stats -> mutable.update { it.copy(folder = stats) } }
                mutable.update { it.copy(folderDone = true) }
            }
        }
    }

    /** Запускає обчислення MD5, SHA-1 і SHA-256 для файлу; повторний виклик під час виконання нічого не робить. */
    fun computeChecksums() {
        if (entry.kind != FileKind.File || checksumJob?.isActive == true) return
        checksumJob = scope.launch {
            mutable.update { it.copy(checksumRunning = true, checksums = emptyMap(), checksumProgress = 0f, checksumError = null) }
            try {
                val size = entry.sizeBytes
                val result = provider.checksums(entry.path, HashAlgorithm.entries.toSet(), io) { processed ->
                    val fraction = if (size != null && size > 0) (processed.toDouble() / size).coerceIn(0.0, 1.0).toFloat() else null
                    mutable.update { it.copy(checksumProgress = fraction) }
                }
                mutable.update { it.copy(checksums = result, checksumProgress = 1f) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: StorageError) {
                mutable.update { it.copy(checksumError = e, checksumProgress = null) }
            } finally {
                mutable.update { it.copy(checksumRunning = false) }
            }
        }
    }

    /** Зупиняє всі обчислення сесії. */
    fun close() {
        folderJob?.cancel()
        checksumJob?.cancel()
    }
}
