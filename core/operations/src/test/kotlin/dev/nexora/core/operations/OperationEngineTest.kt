package dev.nexora.core.operations

import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.testing.InMemoryStorageProvider
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class OperationEngineTest {
    private val aId = ProviderId("a")
    private val bId = ProviderId("b")
    private val a = InMemoryStorageProvider(aId)
    private val b = InMemoryStorageProvider(bId)
    private val rootA = StoragePath(aId)
    private val rootB = StoragePath(bId)

    private fun engine(vararg providers: StorageProvider, step: Long = Long.MAX_VALUE, buffer: Int = 4) =
        OperationEngine(
            providers = { id -> providers.firstOrNull { it.id == id } },
            io = Dispatchers.Unconfined,
            bufferSize = buffer,
            progressStepBytes = step,
        )

    private fun OperationEngine.run(operation: Operation): List<OperationEvent> =
        runBlocking { execute(operation).toList() }

    private fun List<OperationEvent>.result(): OperationResult = (last() as OperationEvent.Finished).result

    private fun write(provider: StorageProvider, path: StoragePath, text: String) = runBlocking {
        provider.openWrite(path, WriteMode.Overwrite).use { it.write(text.toByteArray()) }
    }

    private fun read(provider: StorageProvider, path: StoragePath): String = runBlocking {
        provider.openRead(path).use { String(it.readBytes()) }
    }

    private fun exists(provider: StorageProvider, path: StoragePath): Boolean =
        runBlocking { runCatching { provider.stat(path) }.isSuccess }

    private fun names(provider: StorageProvider, dir: StoragePath): List<String> = runBlocking {
        provider.list(dir).toList().flatten().map { it.name }.sorted()
    }

    private fun tree() {
        runBlocking {
            a.createDirectory(rootA.child("dir"))
            a.createDirectory(rootA.resolve("dir", "sub"))
        }
        write(a, rootA.resolve("dir", "one.txt"), "first file")
        write(a, rootA.resolve("dir", "sub", "two.txt"), "second file content")
    }

    @Test
    fun copiesAFileBetweenProvidersAndKeepsTheSource() {
        write(a, rootA.child("f.txt"), "hello")
        val events = engine(a, b).run(Operation.Copy(listOf(rootA.child("f.txt")), rootB))
        assertTrue(events.result().isSuccess)
        assertEquals(1, events.result().succeeded)
        assertEquals("hello", read(b, rootB.child("f.txt")))
        assertEquals("hello", read(a, rootA.child("f.txt")))
        assertEquals(listOf("f.txt"), names(b, rootB), "no temporary files may remain")
    }

    @Test
    fun copiesADirectoryTreeAndReportsFullProgress() {
        tree()
        val events = engine(a, b, step = 1).run(Operation.Copy(listOf(rootA.child("dir")), rootB))
        assertTrue(events.result().isSuccess)
        assertEquals("first file", read(b, rootB.resolve("dir", "one.txt")))
        assertEquals("second file content", read(b, rootB.resolve("dir", "sub", "two.txt")))
        val last = events.filterIsInstance<OperationEvent.Progress>().last().progress
        assertEquals(last.totalBytes, last.processedBytes)
        assertEquals(2, last.totalFiles)
        assertEquals(2, last.processedFiles)
    }

    @Test
    fun movesAcrossProvidersAndRemovesTheSourceOnlyAfterSuccess() {
        tree()
        val events = engine(a, b).run(Operation.Move(listOf(rootA.child("dir")), rootB))
        assertTrue(events.result().isSuccess)
        assertEquals("second file content", read(b, rootB.resolve("dir", "sub", "two.txt")))
        assertFalse(exists(a, rootA.child("dir")), "source tree must be gone")
    }

    @Test
    fun movesWithinOneProviderWithTheProviderOwnMove() {
        class Counting(private val inner: StorageProvider) : StorageProvider by inner {
            var moves = 0
            override suspend fun move(source: StoragePath, destination: StoragePath) {
                moves++
                inner.move(source, destination)
            }
        }
        val counting = Counting(a)
        tree()
        runBlocking { a.createDirectory(rootA.child("target")) }
        val events = engine(counting).run(Operation.Move(listOf(rootA.child("dir")), rootA.child("target")))
        assertTrue(events.result().isSuccess)
        assertEquals(1, counting.moves)
        assertEquals("first file", read(a, rootA.resolve("target", "dir", "one.txt")))
        assertFalse(exists(a, rootA.child("dir")))
    }

    @Test
    fun conflictFailKeepsBothFilesUntouched() {
        write(a, rootA.child("f"), "new")
        write(b, rootB.child("f"), "old")
        val result = engine(a, b).run(Operation.Copy(listOf(rootA.child("f")), rootB, ConflictPolicy.Fail)).result()
        assertEquals(1, result.failed.size)
        assertTrue(result.failed.single().second is StorageError.AlreadyExists)
        assertEquals("old", read(b, rootB.child("f")))
    }

    @Test
    fun conflictSkipLeavesTheTargetAndCountsTheSkip() {
        write(a, rootA.child("f"), "new")
        write(b, rootB.child("f"), "old")
        val result = engine(a, b).run(Operation.Copy(listOf(rootA.child("f")), rootB, ConflictPolicy.Skip)).result()
        assertTrue(result.isSuccess)
        assertEquals(1, result.skipped)
        assertEquals("old", read(b, rootB.child("f")))
    }

    @Test
    fun conflictOverwriteReplacesTheTarget() {
        write(a, rootA.child("f"), "new and longer")
        write(b, rootB.child("f"), "old")
        val result = engine(a, b).run(Operation.Copy(listOf(rootA.child("f")), rootB, ConflictPolicy.Overwrite)).result()
        assertTrue(result.isSuccess)
        assertEquals("new and longer", read(b, rootB.child("f")))
        assertEquals(listOf("f"), names(b, rootB))
    }

    @Test
    fun conflictKeepBothCreatesANumberedCopy() {
        write(a, rootA.child("report.txt"), "new")
        write(b, rootB.child("report.txt"), "old")
        val result = engine(a, b).run(Operation.Copy(listOf(rootA.child("report.txt")), rootB, ConflictPolicy.KeepBoth)).result()
        assertTrue(result.isSuccess)
        assertEquals("old", read(b, rootB.child("report.txt")))
        assertEquals("new", read(b, rootB.child("report (1).txt")))
    }

    @Test
    fun directoriesMergeAndFilesFollowTheConflictPolicy() {
        tree()
        runBlocking { b.createDirectory(rootB.child("dir")) }
        write(b, rootB.resolve("dir", "one.txt"), "keep me")
        val result = engine(a, b).run(Operation.Copy(listOf(rootA.child("dir")), rootB, ConflictPolicy.Skip)).result()
        assertTrue(result.isSuccess)
        assertEquals("keep me", read(b, rootB.resolve("dir", "one.txt")))
        assertEquals("second file content", read(b, rootB.resolve("dir", "sub", "two.txt")))
    }

    @Test
    fun oneFailedFileDoesNotStopTheBatchAndIsNeverDeletedFromTheSource() {
        // збій під час запису: другий файл не проходить перевірку розміру
        class Truncating(private val inner: StorageProvider, private val badSize: Long) : StorageProvider by inner {
            override suspend fun openWrite(path: StoragePath, mode: WriteMode): OutputStream {
                val real = inner.openWrite(path, mode)
                var written = 0L
                return object : OutputStream() {
                    override fun write(b: Int) {
                        written++
                        if (written <= badSize) real.write(b)
                    }
                    override fun close() = real.close()
                }
            }
        }
        tree()
        val damaged = Truncating(b, badSize = 12L)
        val events = engine(a, damaged).run(Operation.Move(listOf(rootA.child("dir")), rootB))
        val result = events.result()
        // "first file" (10 байт) повна, "second file content" (19 байт) обрізана до 12
        assertEquals(1, result.succeeded)
        assertEquals(1, result.failed.size)
        assertTrue(result.failed.single().second is StorageError.Io)
        assertEquals("first file", read(b, rootB.resolve("dir", "one.txt")))
        assertFalse(exists(a, rootA.resolve("dir", "one.txt")), "verified file is moved")
        assertEquals("second file content", read(a, rootA.resolve("dir", "sub", "two.txt")), "unverified source stays")
        assertTrue(exists(a, rootA.child("dir")), "parent of a failed file must stay")
        assertEquals(emptyList(), names(b, rootB.resolve("dir", "sub")), "no partial result or temp file remains")
    }

    @Test
    fun failsBeforeCopyingWhenThereIsNotEnoughSpace() {
        class Tiny(private val inner: StorageProvider) : StorageProvider by inner {
            override suspend fun freeSpaceBytes(path: StoragePath): Long? = 5L
        }
        write(a, rootA.child("big"), "0123456789")
        val error = assertFailsWith<StorageError.InsufficientSpace> {
            engine(a, Tiny(b)).run(Operation.Copy(listOf(rootA.child("big")), rootB))
        }
        assertEquals(10L, error.requiredBytes)
        assertEquals(emptyList(), names(b, rootB))
    }

    @Test
    fun rejectsPlacingADirectoryIntoItself() {
        tree()
        val result = engine(a).run(Operation.Copy(listOf(rootA.child("dir")), rootA.resolve("dir", "sub"))).result()
        assertEquals(1, result.failed.size)
        assertTrue(result.failed.single().second is IllegalArgumentException)
        assertEquals(listOf("one.txt", "sub"), names(a, rootA.child("dir")))
    }

    @Test
    fun movingIntoTheSameDirectoryIsSkipped() {
        write(a, rootA.child("f"), "x")
        val result = engine(a).run(Operation.Move(listOf(rootA.child("f")), rootA)).result()
        assertEquals(1, result.skipped)
        assertEquals("x", read(a, rootA.child("f")))
    }

    @Test
    fun cancellationRemovesTemporaryFiles() {
        write(a, rootA.child("large"), "x".repeat(10_000))
        runBlocking {
            engine(a, b, step = 1, buffer = 16).execute(Operation.Copy(listOf(rootA.child("large")), rootB))
                .first { it is OperationEvent.Progress }
        }
        assertEquals(emptyList(), names(b, rootB), "cancelled copy must leave no partial or temporary file")
    }

    @Test
    fun deleteRemovesPathsAndReportsMissingOnes() {
        tree()
        val result = engine(a).run(Operation.Delete(listOf(rootA.child("dir"), rootA.child("missing")))).result()
        assertEquals(1, result.succeeded)
        assertEquals(1, result.failed.size)
        assertTrue(result.failed.single().second is StorageError.NotFound)
        assertFalse(exists(a, rootA.child("dir")))
    }
}
