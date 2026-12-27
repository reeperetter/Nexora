package io.github.reeperetter.nexora.files

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.nexora.core.browser.searchByName
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.StoragePath
import io.github.reeperetter.nexora.storage.StorageRegistry
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** Стан екрана пошуку; `null` у ViewModel означає, що пошук закрито. */
data class SearchState(
    val root: StoragePath,
    val includeHidden: Boolean,
    val query: String = "",
    val results: List<FileEntry> = emptyList(),
    val scannedFolders: Int = 0,
    val running: Boolean = false,
    val failed: Boolean = false,
)

@HiltViewModel
class SearchViewModel @Inject constructor(private val registry: StorageRegistry) : ViewModel() {

    private val mutableState = MutableStateFlow<SearchState?>(null)
    val state: StateFlow<SearchState?> = mutableState.asStateFlow()
    private var job: Job? = null

    fun start(root: StoragePath, includeHidden: Boolean) {
        mutableState.value = SearchState(root, includeHidden)
    }

    fun setQuery(query: String) {
        val current = mutableState.value ?: return
        job?.cancel()
        val fresh = SearchState(current.root, current.includeHidden, query, running = query.isNotBlank())
        mutableState.value = fresh
        if (query.isBlank()) return
        val provider = registry.find(fresh.root.provider) ?: return
        job = viewModelScope.launch {
            // коротка пауза, щоб не запускати обхід на кожну літеру
            delay(DEBOUNCE_MS)
            provider.searchByName(fresh.root, query, fresh.includeHidden)
                .flowOn(Dispatchers.IO)
                .conflate()
                .catch { mutableState.value = fresh.copy(running = false, failed = true) }
                .collect {
                    mutableState.value =
                        fresh.copy(results = it.results, scannedFolders = it.scannedFolders, running = !it.done)
                }
        }
    }

    fun close() {
        job?.cancel()
        mutableState.value = null
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
    }
}
