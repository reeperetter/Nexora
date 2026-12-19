package dev.nexora.core.inspect

import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.testing.InMemoryStorageProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class PropertiesSessionTest {
    private val id = ProviderId("mem")
    private val mem = InMemoryStorageProvider(id)
    private val root = StoragePath(id)

    private fun write(path: StoragePath, text: String) = runBlocking {
        mem.openWrite(path, WriteMode.Overwrite).use { it.write(text.toByteArray()) }
    }

    private fun session(path: StoragePath, block: suspend (PropertiesSession) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            runBlocking {
                val entry = mem.stat(path)
                val session = PropertiesSession(mem, entry, scope, Dispatchers.Unconfined)
                withTimeout(10_000) { block(session) }
                session.close()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun measuresAFolderProgressivelyAndMarksItDone() {
        runBlocking {
            mem.createDirectory(root.child("d"))
            mem.createDirectory(root.resolve("d", "s"))
        }
        write(root.resolve("d", "a"), "12")
        write(root.resolve("d", "s", "b"), "345")
        session(root.child("d")) { session ->
            val done = session.state.first { it.folderDone }
            assertEquals(FolderStats(files = 2, directories = 1, totalBytes = 5), done.folder)
            assertFalse(done.checksumRunning)
        }
    }

    @Test
    fun computesChecksumsOnDemandForAFile() {
        write(root.child("abc"), "abc")
        session(root.child("abc")) { session ->
            assertTrue(session.state.value.checksums.isEmpty(), "nothing is computed until requested")
            session.computeChecksums()
            val done = session.state.first { it.checksums.isNotEmpty() && !it.checksumRunning }
            assertEquals(HashAlgorithm.entries.toSet(), done.checksums.keys)
            assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", done.checksums.getValue(HashAlgorithm.SHA1))
            assertEquals(1f, done.checksumProgress)
            assertEquals(null, done.checksumError)
        }
    }

    @Test
    fun aFileThatDisappearsReportsAnErrorInsteadOfCrashing() {
        write(root.child("gone"), "x")
        session(root.child("gone")) { session ->
            mem.delete(root.child("gone"))
            session.computeChecksums()
            val failed = session.state.first { it.checksumError != null }
            assertTrue(failed.checksumError is StorageError.NotFound)
            assertTrue(failed.checksums.isEmpty())
        }
    }

    @Test
    fun foldersHaveNoChecksums() {
        runBlocking { mem.createDirectory(root.child("d")) }
        session(root.child("d")) { session ->
            session.computeChecksums()
            session.state.first { it.folderDone }
            assertFalse(session.state.value.checksumRunning)
            assertTrue(session.state.value.checksums.isEmpty())
        }
    }
}
