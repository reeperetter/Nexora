package dev.nexora.core.browser

import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Стан пошуку після чергової порції: знайдене та кількість переглянутих папок. */
data class SearchProgress(val results: List<FileEntry>, val scannedFolders: Int, val done: Boolean)

/** Частина назви без урахування регістру; якщо є `*` чи `?`, це маска для всієї назви. */
fun nameMatcher(query: String): (String) -> Boolean {
    if (query.none { it == '*' || it == '?' }) return { it.contains(query, ignoreCase = true) }
    val pattern = query.map {
        when (it) {
            '*' -> ".*"
            '?' -> "."
            else -> Regex.escape(it.toString())
        }
    }.joinToString("")
    val regex = Regex(pattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    return { regex.matches(it) }
}

/**
 * Пошук за назвою в [root] і всіх вкладених папках (у ширину).
 * Недоступні вкладені папки пропускаються, символьні посилання не розкриваються.
 */
fun StorageProvider.searchByName(
    root: StoragePath,
    query: String,
    includeHidden: Boolean,
    limit: Int = 1000,
): Flow<SearchProgress> = flow {
    val matches = nameMatcher(query)
    val found = mutableListOf<FileEntry>()
    val queue = ArrayDeque(listOf(root))
    var scanned = 0
    while (queue.isNotEmpty() && found.size < limit) {
        currentCoroutineContext().ensureActive()
        val folder = queue.removeFirst()
        try {
            list(folder).collect { batch ->
                for (entry in batch) {
                    if (!includeHidden && entry.isHidden) continue
                    if (entry.isDirectory) queue.addLast(entry.path)
                    if (found.size < limit && matches(entry.name)) found.add(entry)
                }
            }
        } catch (e: StorageError) {
            if (folder == root) throw e
        }
        scanned++
        emit(SearchProgress(found.toList(), scanned, done = false))
    }
    emit(SearchProgress(found.toList(), scanned, done = true))
}
