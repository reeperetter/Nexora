package dev.nexora.core.browser

import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.testing.InMemoryStorageProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class FileBrowserTest {
    private val id = ProviderId("mem")
    private val mem = InMemoryStorageProvider(id)
    private val root = StoragePath(id)

    private fun write(path: StoragePath, text: String = "x") = runBlocking {
        mem.openWrite(path, WriteMode.Overwrite).use { it.write(text.toByteArray()) }
    }

    private fun dir(path: StoragePath) = runBlocking { mem.createDirectory(path) }

    private fun seed() {
        dir(root.child("docs"))
        dir(root.child("pics"))
        write(root.child("a.txt"))
        write(root.child("b.txt"))
        write(root.child(".secret"))
        write(root.resolve("docs", "inner.txt"))
    }

    private fun session(provider: StorageProvider = mem, block: suspend (FileBrowser) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val browser = FileBrowser({ requested -> if (requested == provider.id) provider else null }, scope)
            runBlocking { withTimeout(20_000) { block(browser) } }
        } finally {
            scope.cancel()
        }
    }

    private suspend fun FileBrowser.await(predicate: (BrowserState) -> Boolean): BrowserState = state.first(predicate)

    private suspend fun FileBrowser.loaded(path: StoragePath): BrowserState = await { it.path == path && !it.isLoading }

    private fun BrowserState.names() = entries.map { it.name }

    @Test
    fun opensADirectoryAndListsVisibleEntriesSorted() = session { browser ->
        seed()
        browser.open(root)
        val state = browser.loaded(root)
        assertEquals(listOf("docs", "pics", "a.txt", "b.txt"), state.names())
        assertFalse(state.canGoUp)
        assertFalse(state.canGoBack)
    }

    @Test
    fun showsHiddenEntriesAndAppliesSortWithoutReloading() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        browser.setShowHidden(true)
        assertEquals(listOf("docs", "pics", ".secret", "a.txt", "b.txt"), browser.await { it.showHidden }.names())
        browser.setSort(SortSpec(SortKey.Name, ascending = false))
        assertEquals(listOf("pics", "docs", "b.txt", "a.txt", ".secret"), browser.await { !it.sort.ascending }.names())
    }

    @Test
    fun navigatesIntoUpBackAndForward() = session { browser ->
        seed()
        val docs = root.child("docs")
        browser.open(root)
        browser.loaded(root)
        browser.open(docs)
        val inDocs = browser.loaded(docs)
        assertEquals(listOf("inner.txt"), inDocs.names())
        assertTrue(inDocs.canGoUp)
        assertTrue(inDocs.canGoBack)

        assertTrue(browser.goUp())
        assertEquals(root, browser.loaded(root).path)
        assertTrue(browser.back())
        assertEquals(docs, browser.loaded(docs).path)
        assertTrue(browser.back())
        assertEquals(root, browser.loaded(root).path)
        assertFalse(browser.state.value.canGoBack)
        assertTrue(browser.forward())
        assertEquals(docs, browser.loaded(docs).path)
    }

    @Test
    fun openingTheSamePathAgainDoesNotGrowHistory() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        browser.open(root)
        assertFalse(browser.loaded(root).canGoBack)
    }

    @Test
    fun navigatingAfterGoingBackDropsForwardHistory() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        browser.open(root.child("docs"))
        browser.loaded(root.child("docs"))
        browser.back()
        browser.loaded(root)
        browser.open(root.child("pics"))
        val state = browser.loaded(root.child("pics"))
        assertFalse(state.canGoForward)
        assertTrue(state.canGoBack)
    }

    @Test
    fun goingUpFromTheRootDoesNothing() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        assertFalse(browser.goUp())
    }

    @Test
    fun reportsNotFoundAndAccessDenied() = session { browser ->
        browser.open(root.child("missing"))
        assertEquals(BrowserError.NotFound, browser.await { it.error != null }.error)

        val denied = object : StorageProvider by mem {
            override fun list(path: StoragePath): Flow<List<FileEntry>> = flow { throw StorageError.AccessDenied(path) }
        }
        session(denied) { guarded ->
            guarded.open(root)
            val state = guarded.await { it.error != null }
            assertEquals(BrowserError.AccessDenied, state.error)
            assertFalse(state.isLoading)
        }
    }

    @Test
    fun showsEntriesProgressivelyWhileLoading() {
        seed()
        val gate = CompletableDeferred<Unit>()
        val gated = object : StorageProvider by mem {
            override fun list(path: StoragePath): Flow<List<FileEntry>> = flow {
                var first = true
                mem.list(path).collect { batch ->
                    emit(batch)
                    if (first) {
                        first = false
                        gate.await()
                    }
                }
            }
        }
        session(gated) { browser ->
            browser.open(root)
            val partial = browser.await { it.entries.isNotEmpty() }
            assertTrue(partial.isLoading, "still loading while the first batch is shown")
            assertTrue(partial.entries.size < 5)
            gate.complete(Unit)
            val done = browser.loaded(root)
            assertEquals(listOf("docs", "pics", "a.txt", "b.txt"), done.names())
        }
    }

    @Test
    fun abandonsAStaleLoadWhenNavigatingAway() {
        seed()
        val slow = object : StorageProvider by mem {
            override fun list(path: StoragePath): Flow<List<FileEntry>> =
                if (path.name == "docs") flow { delay(300); emit(mem.list(path).first()) } else mem.list(path)
        }
        session(slow) { browser ->
            browser.open(root.child("docs"))
            browser.open(root.child("pics"))
            browser.loaded(root.child("pics"))
            delay(500)
            val state = browser.state.value
            assertEquals(root.child("pics"), state.path)
            assertEquals(emptyList(), state.names(), "late batches of the abandoned directory must not appear")
        }
    }

    @Test
    fun selectionToggleSelectAllAndClear() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        browser.toggleSelection(root.child("a.txt"))
        assertEquals(setOf(root.child("a.txt")), browser.await { it.selection.isNotEmpty() }.selection)
        browser.toggleSelection(root.child("a.txt"))
        assertEquals(emptySet(), browser.await { it.selection.isEmpty() }.selection)

        browser.selectAll()
        val all = browser.await { it.selection.isNotEmpty() }.selection
        assertEquals(setOf("docs", "pics", "a.txt", "b.txt"), all.map { it.name }.toSet(), "hidden entries are not selected")
        browser.clearSelection()
        assertEquals(emptySet(), browser.await { it.selection.isEmpty() }.selection)
    }

    @Test
    fun selectionIsClearedOnNavigationButKeptOnRefreshForSurvivors() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        browser.toggleSelection(root.child("a.txt"))
        browser.toggleSelection(root.child("b.txt"))
        browser.await { it.selection.size == 2 }
        runBlocking { mem.delete(root.child("b.txt")) }
        browser.refresh()
        val refreshed = browser.await { !it.isLoading && it.names().none { name -> name == "b.txt" } }
        assertEquals(setOf(root.child("a.txt")), refreshed.selection)

        browser.open(root.child("docs"))
        assertEquals(emptySet(), browser.loaded(root.child("docs")).selection)
    }

    @Test
    fun createsAFolderAndRefreshesTheListing() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        val created = browser.createFolder("новa папка")
        assertEquals(root.child("новa папка"), created.getOrThrow())
        assertTrue(browser.await { s -> s.names().contains("новa папка") }.names().contains("новa папка"))
    }

    @Test
    fun rejectsInvalidAndDuplicateFolderNames() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        assertTrue(browser.createFolder("..").exceptionOrNull() is IllegalArgumentException)
        assertTrue(browser.createFolder("a/b").exceptionOrNull() is IllegalArgumentException)
        assertTrue(browser.createFolder("docs").exceptionOrNull() is StorageError.AlreadyExists)
    }

    @Test
    fun renamesAnEntryAndReportsConflicts() = session { browser ->
        seed()
        browser.open(root)
        browser.loaded(root)
        assertEquals(root.child("c.txt"), browser.rename(root.child("a.txt"), "c.txt").getOrThrow())
        browser.await { s -> s.names().contains("c.txt") && !s.names().contains("a.txt") }
        assertTrue(browser.rename(root.child("b.txt"), "c.txt").exceptionOrNull() is StorageError.AlreadyExists)
        assertTrue(browser.rename(root.child("b.txt"), "x/y").exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun mutationsFailCleanlyWithoutAnOpenDirectory() = session { browser ->
        assertTrue(browser.createFolder("x").exceptionOrNull() is IllegalStateException)
    }
}
