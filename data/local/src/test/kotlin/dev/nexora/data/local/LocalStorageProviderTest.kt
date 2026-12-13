package dev.nexora.data.local

import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.testing.ProviderFixture
import dev.nexora.core.storage.testing.StorageProviderContract
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class LocalStorageProviderTest {
    private val id = ProviderId("local")
    private val root = StoragePath(id)

    private inline fun withTempProvider(batchSize: Int = 2, block: (LocalStorageProvider, Path) -> Unit) {
        val dir = Files.createTempDirectory("nexora-local-test")
        try {
            block(LocalStorageProvider(dir, id, listBatchSize = batchSize), dir)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun passesTheStorageProviderContract() {
        StorageProviderContract.runAll {
            val dir = Files.createTempDirectory("nexora-local-contract")
            ProviderFixture(
                provider = LocalStorageProvider(dir, id, listBatchSize = 2),
                root = root,
                cleanup = { dir.toFile().deleteRecursively() },
            )
        }
    }

    @Test
    fun mapsStoragePathsOntoTheRootDirectory() = withTempProvider { provider, dir ->
        runBlocking {
            provider.createDirectory(root.child("docs"))
            provider.openWrite(root.resolve("docs", "a.txt")).use { it.write("hi".toByteArray()) }
        }
        assertEquals("hi", Files.readString(dir.resolve("docs").resolve("a.txt")))
    }

    @Test
    fun reportsSymlinksWithoutFollowingThem() = withTempProvider { provider, dir ->
        Files.writeString(dir.resolve("target.txt"), "data")
        try {
            Files.createSymbolicLink(dir.resolve("link"), dir.resolve("target.txt"))
        } catch (e: UnsupportedOperationException) {
            return@withTempProvider // файлова система без символьних посилань
        }
        val entries = runBlocking { provider.list(root).toList().flatten() }.associateBy { it.name }
        assertEquals(FileKind.Symlink, entries.getValue("link").kind)
        assertEquals(dir.resolve("target.txt").toString(), entries.getValue("link").symlinkTarget)
        assertEquals(FileKind.File, entries.getValue("target.txt").kind)
    }

    @Test
    fun reportsModificationTimeAndMimeType() = withTempProvider { provider, dir ->
        Files.writeString(dir.resolve("note.txt"), "x")
        val entry = runBlocking { provider.stat(root.child("note.txt")) }
        assertTrue((entry.modifiedAtMillis ?: 0L) > 0L)
        assertEquals("text/plain", entry.mimeType)
    }

    @Test
    fun exposesTheNativePathOfAStoragePath() = withTempProvider { provider, dir ->
        assertEquals(dir.toAbsolutePath().normalize(), provider.nativePath(root))
        assertEquals(dir.toAbsolutePath().normalize().resolve("a").resolve("b.txt"), provider.nativePath(root.resolve("a", "b.txt")))
    }

    @Test
    fun rejectsPathsOfAnotherProvider() = withTempProvider { provider, _ ->
        assertFailsWith<IllegalArgumentException> {
            runBlocking { provider.stat(StoragePath(ProviderId("other"))) }
        }
    }

    @Test
    fun statOfAFileInsideAFileFails() = withTempProvider { provider, dir ->
        Files.writeString(dir.resolve("file"), "x")
        val error = runCatching { runBlocking { provider.stat(root.resolve("file", "child")) } }.exceptionOrNull()
        assertTrue(error is StorageError, "expected StorageError but was $error")
    }
}
