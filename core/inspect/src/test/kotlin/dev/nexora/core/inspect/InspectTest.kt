package dev.nexora.core.inspect

import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.testing.InMemoryStorageProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class InspectTest {
    private val id = ProviderId("mem")
    private val mem = InMemoryStorageProvider(id)
    private val root = StoragePath(id)

    private fun write(path: StoragePath, text: String) = runBlocking {
        mem.openWrite(path, WriteMode.Overwrite).use { it.write(text.toByteArray()) }
    }

    private fun sum(path: StoragePath, algorithm: HashAlgorithm, onProgress: suspend (Long) -> Unit = {}) =
        runBlocking { mem.checksum(path, algorithm, Dispatchers.Unconfined, bufferSize = 2, onProgress = onProgress) }

    @Test
    fun matchesKnownDigestVectors() {
        write(root.child("abc"), "abc")
        assertEquals("900150983cd24fb0d6963f7d28e17f72", sum(root.child("abc"), HashAlgorithm.MD5))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", sum(root.child("abc"), HashAlgorithm.SHA1))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sum(root.child("abc"), HashAlgorithm.SHA256))
    }

    @Test
    fun hashesAnEmptyFile() {
        write(root.child("empty"), "")
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sum(root.child("empty"), HashAlgorithm.SHA256))
    }

    @Test
    fun reportsGrowingProgressUpToTheFileSize() {
        write(root.child("f"), "0123456789")
        val seen = mutableListOf<Long>()
        sum(root.child("f"), HashAlgorithm.SHA256) { seen += it }
        assertEquals(seen.sorted(), seen)
        assertEquals(10L, seen.last())
    }

    @Test
    fun aMissingFileFailsWithNotFound() {
        val error = runCatching { sum(root.child("missing"), HashAlgorithm.MD5) }.exceptionOrNull()
        assertTrue(error is StorageError.NotFound, "was $error")
    }

    @Test
    fun measuresFilesFoldersAndSize() {
        runBlocking {
            mem.createDirectory(root.child("d"))
            mem.createDirectory(root.resolve("d", "sub"))
            mem.createDirectory(root.resolve("d", "sub", "deep"))
        }
        write(root.resolve("d", "a.txt"), "12345")
        write(root.resolve("d", "sub", "b.txt"), "123")
        write(root.resolve("d", "sub", "deep", "c.txt"), "1")
        val last = runBlocking { mem.measure(root.child("d"), emitEvery = 1).toList() }.last()
        assertEquals(FolderStats(files = 3, directories = 2, totalBytes = 9, inaccessible = 0), last)
    }

    @Test
    fun anUnreadableFolderIsCountedAndDoesNotStopTheWalk() {
        runBlocking {
            mem.createDirectory(root.child("d"))
            mem.createDirectory(root.resolve("d", "locked"))
        }
        write(root.resolve("d", "ok.txt"), "abc")
        val guarded = object : StorageProvider by mem {
            override fun list(path: StoragePath): Flow<List<FileEntry>> =
                if (path.name == "locked") flow { throw StorageError.AccessDenied(path) } else mem.list(path)
        }
        val last = runBlocking { guarded.measure(root.child("d")).toList() }.last()
        assertEquals(1L, last.inaccessible)
        assertEquals(1L, last.files)
        assertEquals(3L, last.totalBytes)
    }

    @Test
    fun computesAllChecksumsInOnePass() {
        write(root.child("abc"), "abc")
        var reads = 0
        val counting = object : StorageProvider by mem {
            override suspend fun openRead(path: StoragePath, offset: Long) = mem.openRead(path, offset).also { reads++ }
        }
        val all = runBlocking { counting.checksums(root.child("abc"), HashAlgorithm.entries.toSet(), Dispatchers.Unconfined) }
        assertEquals(1, reads, "the file must be read once for all algorithms")
        assertEquals("900150983cd24fb0d6963f7d28e17f72", all.getValue(HashAlgorithm.MD5))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", all.getValue(HashAlgorithm.SHA1))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", all.getValue(HashAlgorithm.SHA256))
    }
}
