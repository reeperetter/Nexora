package dev.nexora.core.browser

import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface BrowserError {
    data object AccessDenied : BrowserError
    data object NotFound : BrowserError
    data class Failed(val message: String) : BrowserError
}

/** Стан екрана перегляду каталогу. [entries] уже відфільтровано й відсортовано. */
data class BrowserState(
    val path: StoragePath? = null,
    val entries: List<FileEntry> = emptyList(),
    val isLoading: Boolean = false,
    val error: BrowserError? = null,
    val selection: Set<StoragePath> = emptySet(),
    val showHidden: Boolean = false,
    val sort: SortSpec = SortSpec(),
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val canGoUp: Boolean = false,
)

/**
 * Навігація, сортування й виділення для одного перегляду каталогу (розділ 5 ТЗ).
 *
 * Не залежить від Android. Список читається порціями й показується поступово;
 * перехід до іншого каталогу скасовує незавершене читання попереднього.
 * Операції з файлами (копіювання, видалення) сюди не входять: вони йдуть через чергу.
 */
class FileBrowser(
    private val providers: (ProviderId) -> StorageProvider?,
    private val scope: CoroutineScope,
) {
    private data class Internal(
        val path: StoragePath? = null,
        val raw: List<FileEntry> = emptyList(),
        val loading: Boolean = false,
        val error: BrowserError? = null,
        val selection: Set<StoragePath> = emptySet(),
        val showHidden: Boolean = false,
        val sort: SortSpec = SortSpec(),
        val back: List<StoragePath> = emptyList(),
        val forward: List<StoragePath> = emptyList(),
    ) {
        fun visible(): List<FileEntry> = raw.arranged(showHidden, sort)

        fun starting(path: StoragePath, keepSelection: Boolean = false) = copy(
            path = path,
            raw = emptyList(),
            loading = true,
            error = null,
            selection = if (keepSelection) selection else emptySet(),
        )

        fun toState() = BrowserState(
            path = path,
            entries = visible(),
            isLoading = loading,
            error = error,
            selection = selection,
            showHidden = showHidden,
            sort = sort,
            canGoBack = back.isNotEmpty(),
            canGoForward = forward.isNotEmpty(),
            canGoUp = path?.parent != null,
        )
    }

    private val internal = MutableStateFlow(Internal())
    private var loadJob: Job? = null

    /** Фільтрація й сортування великих каталогів виконуються поза головним потоком. */
    val state: StateFlow<BrowserState> =
        internal.map { it.toState() }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, Internal().toState())

    /** Переходить до каталогу й додає поточний до історії «Назад». */
    fun open(path: StoragePath) {
        internal.update { cur ->
            val pushed = if (cur.path != null && cur.path != path) cur.back + cur.path else cur.back
            cur.starting(path).copy(back = pushed, forward = if (cur.path != path) emptyList() else cur.forward)
        }
        load(path)
    }

    fun goUp(): Boolean {
        val parent = internal.value.path?.parent ?: return false
        open(parent)
        return true
    }

    fun back(): Boolean {
        var target: StoragePath? = null
        internal.update { cur ->
            val previous = cur.back.lastOrNull()
            target = previous
            if (previous == null) {
                cur
            } else {
                cur.starting(previous).copy(
                    back = cur.back.dropLast(1),
                    forward = cur.path?.let { cur.forward + it } ?: cur.forward,
                )
            }
        }
        target?.let(::load)
        return target != null
    }

    fun forward(): Boolean {
        var target: StoragePath? = null
        internal.update { cur ->
            val next = cur.forward.lastOrNull()
            target = next
            if (next == null) {
                cur
            } else {
                cur.starting(next).copy(
                    forward = cur.forward.dropLast(1),
                    back = cur.path?.let { cur.back + it } ?: cur.back,
                )
            }
        }
        target?.let(::load)
        return target != null
    }

    /** Перечитує поточний каталог, зберігаючи виділення тих елементів, що лишилися. */
    fun refresh() {
        val path = internal.value.path ?: return
        internal.update { it.starting(path, keepSelection = true) }
        load(path)
    }

    fun setSort(sort: SortSpec) = internal.update { it.copy(sort = sort) }

    fun setShowHidden(show: Boolean) = internal.update { it.copy(showHidden = show) }

    fun toggleSelection(path: StoragePath) = internal.update { cur ->
        cur.copy(selection = if (path in cur.selection) cur.selection - path else cur.selection + path)
    }

    /** Виділяє всі видимі елементи поточного каталогу. */
    fun selectAll() = internal.update { cur -> cur.copy(selection = cur.visible().mapTo(LinkedHashSet()) { it.path }) }

    fun clearSelection() = internal.update { it.copy(selection = emptySet()) }

    /** Створює папку в поточному каталозі й оновлює список. */
    suspend fun createFolder(name: String): Result<StoragePath> = mutate { dir, provider ->
        require(StoragePath.isValidSegment(name)) { "Invalid folder name: '$name'" }
        dir.child(name).also { provider.createDirectory(it) }
    }

    /** Перейменовує об'єкт поточного каталогу й оновлює список. */
    suspend fun rename(path: StoragePath, newName: String): Result<StoragePath> = mutate { _, provider ->
        require(StoragePath.isValidSegment(newName)) { "Invalid name: '$newName'" }
        provider.rename(path, newName)
    }

    private suspend fun <T> mutate(block: suspend (StoragePath, StorageProvider) -> T): Result<T> {
        val dir = internal.value.path ?: return Result.failure(IllegalStateException("No directory is open"))
        val provider = providers(dir.provider) ?: return Result.failure(IllegalStateException("Unknown provider"))
        return try {
            val value = block(dir, provider)
            refresh()
            Result.success(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: StorageError) {
            Result.failure(e)
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        }
    }

    private fun load(path: StoragePath) {
        loadJob?.cancel()
        val provider = providers(path.provider)
        loadJob = scope.launch(Dispatchers.Default) {
            if (provider == null) {
                internal.update { if (it.path == path) it.copy(loading = false, error = BrowserError.Failed("Unknown provider")) else it }
                return@launch
            }
            try {
                provider.list(path).collect { batch ->
                    internal.update { cur -> if (cur.path == path) cur.copy(raw = cur.raw + batch) else cur }
                }
                internal.update { cur ->
                    if (cur.path != path) {
                        cur
                    } else {
                        val present = cur.raw.mapTo(HashSet()) { it.path }
                        cur.copy(loading = false, selection = cur.selection.filterTo(LinkedHashSet()) { it in present })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: StorageError) {
                internal.update { cur -> if (cur.path == path) cur.copy(loading = false, error = e.toBrowserError()) else cur }
            }
        }
    }

    private fun StorageError.toBrowserError(): BrowserError = when (this) {
        is StorageError.AccessDenied -> BrowserError.AccessDenied
        is StorageError.NotFound -> BrowserError.NotFound
        else -> BrowserError.Failed(message ?: "Error")
    }
}
