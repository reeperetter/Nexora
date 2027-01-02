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
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class SearchByNameTest {
    private val id = ProviderId("mem")
    private val mem = InMemoryStorageProvider(id)
    private val root = StoragePath(id)

    private fun file(path: StoragePath) = runBlocking {
        mem.openWrite(path, WriteMode.Overwrite).use { it.write(byteArrayOf(1)) }
    }

    private fun dir(path: StoragePath) = runBlocking { mem.createDirectory(path) }

    private fun tree() {
        dir(root.child("docs"))
        dir(root.resolve("docs", "deep"))
        dir(root.child(".hidden"))
        file(root.child("report.txt"))
        file(root.resolve("docs", "Report-final.txt"))
        file(root.resolve("docs", "deep", "old report.txt"))
        file(root.resolve("docs", "notes.md"))
        file(root.resolve(".hidden", "report-secret.txt"))
        file(root.child(".report-dot.txt"))
    }

    private fun last(provider: StorageProvider, query: String, hidden: Boolean = false, limit: Int = 1000): SearchProgress =
        runBlocking { provider.searchByName(root, query, hidden, limit).toList() }.last()

    private fun names(progress: SearchProgress) = progress.results.map { it.name }

    @Test
    fun findsMatchesInNestedFoldersShallowestFirst() {
        tree()
        val result = last(mem, "report")
        assertEquals(listOf("report.txt", "Report-final.txt", "old report.txt"), names(result), "breadth-first order")
        assertTrue(result.done)
    }

    @Test
    fun matchesFoldersAsWellAsFiles() {
        tree()
        assertEquals(listOf("deep"), names(last(mem, "dee")))
    }

    @Test
    fun hiddenEntriesAndTheContentsOfHiddenFoldersAreSkippedByDefault() {
        tree()
        assertTrue("report-secret.txt" !in names(last(mem, "report")))
        assertTrue(".report-dot.txt" !in names(last(mem, "report")))
        val withHidden = names(last(mem, "report", hidden = true))
        assertTrue("report-secret.txt" in withHidden)
        assertTrue(".report-dot.txt" in withHidden)
    }

    @Test
    fun masksMatchTheWholeNameAcrossFolders() {
        tree()
        assertEquals(listOf("report.txt"), names(last(mem, "report.???")))
        assertEquals(listOf("notes.md"), names(last(mem, "*.md")))
    }

    @Test
    fun stopsAtTheLimitAndStillReportsCompletion() {
        tree()
        val result = last(mem, "report", limit = 2)
        assertEquals(2, result.results.size)
        assertTrue(result.done)
    }

    @Test
    fun countsScannedFoldersAndEmitsProgressBeforeTheEnd() {
        tree()
        val emissions = runBlocking { mem.searchByName(root, "report", includeHidden = false).toList() }
        assertTrue(emissions.size >= 2, "intermediate progress is emitted")
        assertTrue(emissions.dropLast(1).all { !it.done })
        assertEquals(3, emissions.last().scannedFolders, "root, docs and docs/deep; the hidden folder is not entered")
    }

    @Test
    fun anUnreadableSubfolderIsSkippedButTheRestIsSearched() {
        tree()
        val guarded = object : StorageProvider by mem {
            override fun list(path: StoragePath): Flow<List<FileEntry>> =
                if (path.name == "deep") flow { throw StorageError.AccessDenied(path) } else mem.list(path)
        }
        val result = last(guarded, "report")
        assertEquals(listOf("report.txt", "Report-final.txt"), names(result))
        assertTrue(result.done)
    }

    @Test
    fun anUnreadableRootIsReportedInsteadOfAnEmptyResult() {
        val denied = object : StorageProvider by mem {
            override fun list(path: StoragePath): Flow<List<FileEntry>> = flow { throw StorageError.AccessDenied(path) }
        }
        assertFailsWith<StorageError.AccessDenied> { last(denied, "x") }
    }

    @Test
    fun takingTheFirstEmissionDoesNotScanTheWholeTree() {
        tree()
        var listed = 0
        val counting = object : StorageProvider by mem {
            override fun list(path: StoragePath): Flow<List<FileEntry>> {
                listed++
                return mem.list(path)
            }
        }
        runBlocking { counting.searchByName(root, "report", includeHidden = false).first() }
        assertEquals(1, listed, "cancelling after the first folder must stop the walk")
    }
}
