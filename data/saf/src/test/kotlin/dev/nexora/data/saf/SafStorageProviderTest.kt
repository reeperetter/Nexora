package dev.nexora.data.saf

import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.testing.ProviderFixture
import dev.nexora.core.storage.testing.StorageProviderContract
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class SafStorageProviderTest {
    private val id = ProviderId("saf-test")
    private val root = StoragePath(id)

    private fun write(provider: StorageProvider, path: StoragePath, text: String) = runBlocking {
        provider.openWrite(path, WriteMode.Overwrite).use { it.write(text.toByteArray()) }
    }

    private fun read(provider: StorageProvider, path: StoragePath) = runBlocking {
        provider.openRead(path).use { String(it.readBytes()) }
    }

    private fun names(provider: StorageProvider, dir: StoragePath) = runBlocking {
        provider.list(dir).toList().flatten().map { it.name }.sorted()
    }

    @Test
    fun passesTheStorageProviderContract() {
        StorageProviderContract.runAll { ProviderFixture(SafStorageProvider(id, FakeSafBackend()), root) }
    }

    @Test
    fun passesTheContractWhenIdsStayStableAfterRename() {
        StorageProviderContract.runAll { ProviderFixture(SafStorageProvider(id, FakeSafBackend(renameChangesIds = false)), root) }
    }

    @Test
    fun anAutoRenamedCreationIsRolledBackAndReportedAsExisting() {
        val provider = SafStorageProvider(id, FakeSafBackend())
        write(provider, root.child("f.txt"), "original")
        assertFailsWith<StorageError.AlreadyExists> { runBlocking { provider.openWrite(root.child("f.txt"), WriteMode.CreateNew) } }
        assertFailsWith<StorageError.AlreadyExists> { runBlocking { provider.createDirectory(root.child("f.txt")) } }
        assertEquals(listOf("f.txt"), names(provider, root), "no 'f (1).txt' copy may be left behind")
        assertEquals("original", read(provider, root.child("f.txt")))
    }

    @Test
    fun staleDocumentIdsAreRecoveredByLookingTheNameUpAgain() {
        val backend = FakeSafBackend()
        val provider = SafStorageProvider(id, backend)
        runBlocking { provider.createDirectory(root.child("d")) }
        write(provider, root.resolve("d", "f.txt"), "data")
        names(provider, root.child("d"))

        backend.regenerateIds()

        assertEquals("data", read(provider, root.resolve("d", "f.txt")))
        assertEquals(4L, runBlocking { provider.stat(root.resolve("d", "f.txt")) }.sizeBytes)
    }

    @Test
    fun renamingADirectoryKeepsItsChildrenReachable() {
        val provider = SafStorageProvider(id, FakeSafBackend(renameChangesIds = true))
        runBlocking { provider.createDirectory(root.child("old")) }
        write(provider, root.resolve("old", "child.txt"), "c")
        runBlocking { provider.rename(root.child("old"), "new") }
        assertEquals("c", read(provider, root.resolve("new", "child.txt")))
        assertFailsWith<StorageError.NotFound> { runBlocking { provider.stat(root.resolve("old", "child.txt")) } }
    }

    @Test
    fun cachedIdsAvoidRelistingTheParentOnEveryLookup() {
        val backend = FakeSafBackend()
        val provider = SafStorageProvider(id, backend)
        write(provider, root.child("a"), "1")
        write(provider, root.child("b"), "2")
        names(provider, root)
        val before = backend.childrenCalls
        repeat(3) { runBlocking { provider.stat(root.child("a")) } }
        runBlocking { provider.stat(root.child("b")) }
        assertEquals(before, backend.childrenCalls, "known paths must be resolved without listing")
    }

    @Test
    fun movesAcrossFoldersAndRenamesInOneCall() {
        val provider = SafStorageProvider(id, FakeSafBackend())
        runBlocking {
            provider.createDirectory(root.child("a"))
            provider.createDirectory(root.child("b"))
        }
        write(provider, root.resolve("a", "f"), "payload")
        runBlocking { provider.move(root.resolve("a", "f"), root.resolve("b", "g")) }
        assertEquals("payload", read(provider, root.resolve("b", "g")))
        assertEquals(emptyList(), names(provider, root.child("a")))

        runBlocking { provider.move(root.resolve("b", "g"), root.resolve("b", "h")) }
        assertEquals(listOf("h"), names(provider, root.child("b")), "a move inside one folder is a rename")
    }

    @Test
    fun aSystemThatCannotMoveReportsUnsupportedAndKeepsTheSource() {
        val backend = FakeSafBackend().apply { moveSupported = false }
        val provider = SafStorageProvider(id, backend)
        runBlocking {
            provider.createDirectory(root.child("a"))
            provider.createDirectory(root.child("b"))
        }
        write(provider, root.resolve("a", "f"), "keep")
        assertFailsWith<StorageError.Unsupported> { runBlocking { provider.move(root.resolve("a", "f"), root.resolve("b", "f")) } }
        assertEquals("keep", read(provider, root.resolve("a", "f")))
    }

    @Test
    fun exposesTheSystemDocumentIdOfAPath() {
        val backend = FakeSafBackend()
        val provider = SafStorageProvider(id, backend)
        runBlocking { provider.createDirectory(root.child("d")) }
        write(provider, root.resolve("d", "f.txt"), "x")

        val documentId = runBlocking { provider.documentId(root.resolve("d", "f.txt")) }

        assertEquals("f.txt", runBlocking { backend.stat(documentId) }?.name)
        assertEquals(runBlocking { backend.stat(backend.rootDocumentId) }?.id, runBlocking { provider.documentId(root) })
        assertFailsWith<StorageError.NotFound> { runBlocking { provider.documentId(root.child("missing")) } }
    }

    @Test
    fun namesTheAppCannotRepresentAreSkippedInListings() {
        val backend = FakeSafBackend()
        val provider = SafStorageProvider(id, backend)
        write(provider, root.child("ok"), "x")
        backend.addForeign("bad/name")
        assertEquals(listOf("ok"), names(provider, root))
    }

    @Test
    fun backendFailuresAreMappedToStorageErrors() {
        val backend = FakeSafBackend()
        val provider = SafStorageProvider(id, backend)
        write(provider, root.child("f"), "x")
        backend.denyAll = true
        val error = runCatching { runBlocking { provider.stat(root) } }.exceptionOrNull()
        assertTrue(error is StorageError.AccessDenied, "was $error")
    }
}
