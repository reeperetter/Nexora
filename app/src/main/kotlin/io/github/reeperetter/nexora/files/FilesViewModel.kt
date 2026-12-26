package io.github.reeperetter.nexora.files

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.nexora.core.appearance.AppearanceSettings
import dev.nexora.core.appearance.ThemeMode
import dev.nexora.core.browser.BrowserState
import dev.nexora.core.browser.FileBrowser
import dev.nexora.core.browser.SortSpec
import dev.nexora.core.inspect.PropertiesSession
import dev.nexora.core.inspect.PropertiesState
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StoragePath
import dev.nexora.core.operations.ConflictPolicy
import dev.nexora.core.operations.Operation
import dev.nexora.core.operations.OperationQueue
import io.github.reeperetter.nexora.operations.OperationLauncher
import io.github.reeperetter.nexora.settings.SettingsRepository
import io.github.reeperetter.nexora.storage.StorageInfo
import io.github.reeperetter.nexora.storage.StorageRegistry
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Вміст буфера обміну файлового менеджера: що копіювати чи переміщувати при вставці. */
data class Clipboard(val paths: List<StoragePath>, val move: Boolean)

/** Одноразові події для екрана, які потребують контексту Activity. */
sealed interface FilesEvent {
    /** Відкрити файл у стороннього застосунку; [chooser] завжди показує вибір програми. */
    data class OpenFile(val entry: FileEntry, val chooser: Boolean) : FilesEvent
}

@HiltViewModel
class FilesViewModel @Inject constructor(
    private val registry: StorageRegistry,
    private val launcher: OperationLauncher,
    private val settingsRepository: SettingsRepository,
    queue: OperationQueue,
) : ViewModel() {

    private val browser = FileBrowser({ id -> registry.find(id) }, viewModelScope)

    val state: StateFlow<BrowserState> = browser.state

    /** Доступні сховища: внутрішня пам'ять і додані користувачем SD-карти чи USB. */
    val storages: StateFlow<List<StorageInfo>> = registry.storages

    // Тема потрібна ще до першого кадру, щоб не було спалаху не тієї теми, тому перше значення читаємо одразу.
    private val initialAppearance: AppearanceSettings = runBlocking {
        withTimeoutOrNull(INITIAL_READ_TIMEOUT_MS) { settingsRepository.appearance.first() }
    } ?: AppearanceSettings()

    val appearance: StateFlow<AppearanceSettings> =
        settingsRepository.appearance.stateIn(viewModelScope, SharingStarted.Eagerly, initialAppearance)

    /** Вигляд «сітка» чи «список» зберігається між запусками. */
    val gridMode: StateFlow<Boolean> = settingsRepository.settings
        .map { it.gridMode }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val clipboardState = MutableStateFlow<Clipboard?>(null)
    val clipboard: StateFlow<Clipboard?> = clipboardState.asStateFlow()

    private val errorState = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = errorState.asStateFlow()

    private val propertiesState = MutableStateFlow<PropertiesState?>(null)
    val properties: StateFlow<PropertiesState?> = propertiesState.asStateFlow()
    private var propertiesSession: PropertiesSession? = null
    private var propertiesJob: Job? = null

    private val eventChannel = Channel<FilesEvent>(Channel.BUFFERED)
    val events: Flow<FilesEvent> = eventChannel.receiveAsFlow()

    init {
        // Єдине джерело правди для сортування й прихованих файлів: збережені налаштування.
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                browser.setSort(settings.sort)
                browser.setShowHidden(settings.showHidden)
            }
        }
        // Завершення завдання змінює вміст каталогів, тож перечитуємо поточний.
        viewModelScope.launch {
            queue.jobs
                .map { jobs -> jobs.count { !it.isActive } }
                .distinctUntilChanged()
                .drop(1)
                .collect { browser.refresh() }
        }
    }

    /** Відкриває корінь локального сховища, якщо ще нічого не відкрито. Викликати після надання доступу. */
    fun start() {
        viewModelScope.launch {
            // Спершу застосовуємо збережені налаштування, щоб список не «перескакував» після відкриття.
            val saved = settingsRepository.settings.first()
            browser.setSort(saved.sort)
            browser.setShowHidden(saved.showHidden)
            if (browser.state.value.path == null) browser.open(StoragePath(LOCAL_PROVIDER))
        }
    }

    /** Каталог відкриває в цьому ж екрані, файл передає стороннім застосункам. */
    fun open(entry: FileEntry) {
        when (entry.kind) {
            FileKind.Directory -> browser.open(entry.path)
            FileKind.File -> eventChannel.trySend(FilesEvent.OpenFile(entry, chooser = false))
            else -> Unit
        }
    }

    /** Відкриває єдиний виділений файл із явним вибором застосунку. */
    fun openSelectionWith() {
        val current = browser.state.value
        val entry = current.entries.singleOrNull { it.path in current.selection && it.kind == FileKind.File } ?: return
        eventChannel.trySend(FilesEvent.OpenFile(entry, chooser = true))
        browser.clearSelection()
    }

    /** Стискає виділене в один ZIP у поточній папці через чергу операцій. */
    fun compressSelection() {
        val current = browser.state.value
        val destination = current.path ?: return
        val sources = current.selection.toList()
        if (sources.isEmpty()) return
        val single = current.entries.singleOrNull { it.path in current.selection }
        val name = when {
            sources.size != 1 || single == null -> DEFAULT_ARCHIVE_NAME
            single.kind == FileKind.File -> single.name.substringBeforeLast('.', single.name).ifEmpty { single.name }
            else -> single.name
        }
        launcher.enqueue(Operation.Compress(sources, destination, name))
        browser.clearSelection()
    }

    /** Розпаковує єдиний виділений ZIP у нову папку поруч. */
    fun extractSelection() {
        val current = browser.state.value
        val destination = current.path ?: return
        val archive = current.entries.singleOrNull { it.path in current.selection && it.kind == FileKind.File } ?: return
        launcher.enqueue(Operation.Extract(archive.path, destination))
        browser.clearSelection()
    }

    /** Відкриває властивості єдиного виділеного об'єкта; розмір папки рахується поступово. */
    fun showProperties() {
        val current = browser.state.value
        val entry = current.entries.singleOrNull { it.path in current.selection } ?: return
        val provider = registry.find(entry.path.provider) ?: return
        closeProperties()
        val session = PropertiesSession(provider, entry, viewModelScope + Dispatchers.Default)
        propertiesSession = session
        propertiesJob = viewModelScope.launch { session.state.collect { propertiesState.value = it } }
        browser.clearSelection()
    }

    fun computeChecksums() {
        propertiesSession?.computeChecksums()
    }

    fun dismissProperties() {
        closeProperties()
        propertiesState.value = null
    }

    private fun closeProperties() {
        propertiesJob?.cancel()
        propertiesSession?.close()
        propertiesJob = null
        propertiesSession = null
    }

    override fun onCleared() {
        closeProperties()
    }

    fun openStorage(id: ProviderId) = browser.open(StoragePath(id))

    /** Запам'ятовує доступ до обраного дерева SAF і відкриває нове сховище. */
    fun addStorage(uri: Uri) {
        registry.addTree(uri)
            .onSuccess { openStorage(it) }
            .onFailure { errorState.value = it }
    }

    /** Забирає доступ до сховища; якщо воно було відкрите, повертає на внутрішню пам'ять. */
    fun removeStorage(id: ProviderId) {
        registry.remove(id)
        if (browser.state.value.path?.provider == id) openStorage(LOCAL_PROVIDER)
    }

    fun showError(error: Throwable) {
        errorState.value = error
    }

    fun openPath(path: StoragePath) = browser.open(path)
    fun goUp() = browser.goUp()
    fun refresh() = browser.refresh()
    fun toggleSelection(path: StoragePath) = browser.toggleSelection(path)
    fun selectAll() = browser.selectAll()
    fun clearSelection() = browser.clearSelection()

    fun setSort(sort: SortSpec) {
        viewModelScope.launch { settingsRepository.update { it.copy(sort = sort) } }
    }

    fun setShowHidden(show: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(showHidden = show) } }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.updateAppearance { it.copy(themeMode = mode) } }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.updateAppearance { it.copy(dynamicColor = enabled) } }
    }

    fun setAmoledBlack(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.updateAppearance { it.copy(amoledBlack = enabled) } }
    }

    fun toggleGrid() {
        viewModelScope.launch { settingsRepository.update { it.copy(gridMode = !it.gridMode) } }
    }

    fun copySelection() = holdSelection(move = false)
    fun cutSelection() = holdSelection(move = true)

    private fun holdSelection(move: Boolean) {
        val selected = browser.state.value.selection.toList()
        if (selected.isEmpty()) return
        clipboardState.value = Clipboard(selected, move)
        browser.clearSelection()
    }

    /** Вставляє вміст буфера в поточний каталог через чергу. Під час конфлікту імен зберігає обидва файли. */
    fun paste() {
        val clip = clipboardState.value ?: return
        val destination = browser.state.value.path ?: return
        val operation = if (clip.move) {
            Operation.Move(clip.paths, destination, ConflictPolicy.KeepBoth)
        } else {
            Operation.Copy(clip.paths, destination, ConflictPolicy.KeepBoth)
        }
        launcher.enqueue(operation)
        clipboardState.value = null
    }

    fun deleteSelection() {
        val selected = browser.state.value.selection.toList()
        if (selected.isEmpty()) return
        launcher.enqueue(Operation.Delete(selected))
        browser.clearSelection()
    }

    fun createFolder(name: String) {
        viewModelScope.launch { browser.createFolder(name).onFailure { errorState.value = it } }
    }

    fun rename(path: StoragePath, newName: String) {
        viewModelScope.launch {
            browser.rename(path, newName).onSuccess { browser.clearSelection() }.onFailure { errorState.value = it }
        }
    }

    fun dismissError() {
        errorState.value = null
    }

    companion object {
        /** Ідентифікатор локального провайдера з [io.github.reeperetter.nexora.di.AppModule]. */
        val LOCAL_PROVIDER = ProviderId("local")

        /** Назва архіву, коли стискається кілька об'єктів одразу. */
        const val DEFAULT_ARCHIVE_NAME = "Archive"

        private const val INITIAL_READ_TIMEOUT_MS = 300L
    }
}
