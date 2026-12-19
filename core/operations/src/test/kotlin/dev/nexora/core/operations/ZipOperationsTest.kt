package dev.nexora.core.operations

import dev.nexora.core.archive.CorruptArchiveException
import dev.nexora.core.archive.UnsafeEntryException
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.testing.InMemoryStorageProvider
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class ZipOperationsTest {
    private val id = ProviderId("m")
    private val mem = InMemoryStorageProvider(id)
    private val root = StoragePath(id)

    private fun engine() = OperationEngine({ mem }, io = Dispatchers.Unconfined, bufferSize = 64, progressStepBytes = 1)

    private fun run(operation: Operation): List<OperationEvent> = runBlocking { engine().execute(operation).toList() }

    private fun List<OperationEvent>.result() = (last() as OperationEvent.Finished).result

    private fun write(path: StoragePath, bytes: ByteArray) = runBlocking {
        mem.openWrite(path, WriteMode.Overwrite).use { it.write(bytes) }
    }

    private fun read(path: StoragePath) = runBlocking { mem.openRead(path).use { String(it.readBytes()) } }

    private fun names(dir: StoragePath) = runBlocking { mem.list(dir).toList().flatten().map { it.name }.sorted() }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun compressesAndExtractsThroughTheEngineWithProgress() {
        runBlocking { mem.createDirectory(root.child("docs")) }
        write(root.resolve("docs", "a.txt"), "alpha".toByteArray())
        write(root.child("b.txt"), "beta".toByteArray())

        val compressed = run(Operation.Compress(listOf(root.child("docs"), root.child("b.txt")), root, "pack"))
        assertTrue(compressed.result().isSuccess)
        assertEquals(2, compressed.result().succeeded)
        assertEquals(listOf("b.txt", "docs", "pack.zip"), names(root))
        val lastProgress = compressed.filterIsInstance<OperationEvent.Progress>().last().progress
        assertEquals(1f, lastProgress.fraction)

        val extracted = run(Operation.Extract(root.child("pack.zip"), root))
        assertTrue(extracted.result().isSuccess)
        assertEquals(2, extracted.result().succeeded)
        assertEquals("alpha", read(root.resolve("pack", "docs", "a.txt")))
        assertEquals("beta", read(root.resolve("pack", "b.txt")))
        assertEquals(1f, extracted.filterIsInstance<OperationEvent.Progress>().last().progress.fraction)
    }

    @Test
    fun compressionNeverOverwritesAnExistingArchive() {
        write(root.child("a.txt"), "x".toByteArray())
        run(Operation.Compress(listOf(root.child("a.txt")), root, "out.zip"))
        run(Operation.Compress(listOf(root.child("a.txt")), root, "out.zip"))
        assertEquals(listOf("a.txt", "out (1).zip", "out.zip"), names(root))
    }

    @Test
    fun extractionGoesIntoANewNumberedFolderWhenTheNameIsTaken() {
        write(root.child("data.zip"), zip("f.txt" to "x".toByteArray()))
        runBlocking { mem.createDirectory(root.child("data")) }
        write(root.resolve("data", "mine.txt"), "keep".toByteArray())
        val result = run(Operation.Extract(root.child("data.zip"), root)).result()
        assertTrue(result.isSuccess)
        assertEquals("keep", read(root.resolve("data", "mine.txt")))
        assertEquals("x", read(root.resolve("data (1)", "f.txt")))
    }

    @Test
    fun unsafeEntriesAreReportedWhileTheRestIsExtracted() {
        write(root.child("evil.zip"), zip("../escape.txt" to "bad".toByteArray(), "ok.txt" to "good".toByteArray()))
        val events = run(Operation.Extract(root.child("evil.zip"), root))
        val result = events.result()
        assertEquals(1, result.succeeded)
        assertEquals(1, result.failed.size)
        assertTrue(result.failed.single().second is UnsafeEntryException)
        assertEquals("good", read(root.resolve("evil", "ok.txt")))
        assertEquals(listOf("evil", "evil.zip"), names(root), "nothing escaped the extraction folder")
    }

    @Test
    fun aDamagedArchiveFailsTheJobAndLeavesNoFolder() {
        val bytes = zip("a.bin" to ByteArray(20_000).also { java.util.Random(2).nextBytes(it) })
        write(root.child("cut.zip"), bytes.copyOf(bytes.size / 2))
        val result = run(Operation.Extract(root.child("cut.zip"), root)).result()
        assertEquals(1, result.failed.size)
        assertTrue(result.failed.single().second is CorruptArchiveException)
        assertEquals(listOf("cut.zip"), names(root))
    }

    @Test
    fun aNotAZipFileIsReportedAsCorrupt() {
        write(root.child("fake.zip"), "this is not a zip archive at all".toByteArray())
        val result = run(Operation.Extract(root.child("fake.zip"), root)).result()
        assertEquals(1, result.failed.size)
        assertEquals(listOf("fake.zip"), names(root))
    }

    @Test
    fun missingSourcesAndNonFilesFailGracefully() {
        val missing = run(Operation.Extract(root.child("none.zip"), root)).result()
        assertEquals(1, missing.failed.size)
        runBlocking { mem.createDirectory(root.child("dir.zip")) }
        val directory = run(Operation.Extract(root.child("dir.zip"), root)).result()
        assertEquals(1, directory.failed.size)
        val noSources = run(Operation.Compress(listOf(root.child("ghost")), root, "x")).result()
        assertEquals(1, noSources.failed.size)
        assertEquals(listOf("dir.zip"), names(root))
    }
}
