package dev.nexora.core.archive

import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.testing.InMemoryStorageProvider
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class ZipTest {
    private val aId = ProviderId("a")
    private val bId = ProviderId("b")
    private val a = InMemoryStorageProvider(aId)
    private val b = InMemoryStorageProvider(bId)
    private val rootA = StoragePath(aId)
    private val rootB = StoragePath(bId)
    private val registry: (ProviderId) -> StorageProvider? = { id -> listOf<StorageProvider>(a, b).firstOrNull { it.id == id } }

    private fun write(provider: StorageProvider, path: StoragePath, text: String) = runBlocking {
        provider.openWrite(path, WriteMode.Overwrite).use { it.write(text.toByteArray()) }
    }

    private fun writeBytes(provider: StorageProvider, path: StoragePath, bytes: ByteArray) = runBlocking {
        provider.openWrite(path, WriteMode.Overwrite).use { it.write(bytes) }
    }

    private fun read(provider: StorageProvider, path: StoragePath): String = runBlocking {
        provider.openRead(path).use { String(it.readBytes()) }
    }

    private fun names(provider: StorageProvider, dir: StoragePath): List<String> = runBlocking {
        provider.list(dir).toList().flatten().map { it.name }.sorted()
    }

    private fun exists(provider: StorageProvider, path: StoragePath) = runBlocking { runCatching { provider.stat(path) }.isSuccess }

    private fun zipBytes(vararg entries: Pair<String, ByteArray?>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                if (data != null) zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun replaceAll(source: ByteArray, from: ByteArray, to: ByteArray): ByteArray {
        require(from.size == to.size)
        val result = source.copyOf()
        var index = 0
        while (index <= result.size - from.size) {
            if (from.indices.all { result[index + it] == from[it] }) {
                to.copyInto(result, index)
                index += from.size
            } else {
                index++
            }
        }
        return result
    }

    private fun extract(
        archive: StoragePath,
        limits: ExtractLimits = ExtractLimits(),
        source: StorageProvider = a,
    ): ExtractResult = runBlocking {
        ZipExtractor(limits, bufferSize = 64, io = Dispatchers.Unconfined)
            .extract(source, archive, ZipExtractor.ExtractTarget(b, rootB.child("out")))
    }

    @Test
    fun roundTripKeepsContentUnicodeNamesAndEmptyFolders() {
        runBlocking {
            a.createDirectory(rootA.child("data"))
            a.createDirectory(rootA.resolve("data", "порожня"))
            a.createDirectory(rootA.resolve("data", "sub"))
        }
        write(a, rootA.resolve("data", "файл №1.txt"), "привіт")
        write(a, rootA.resolve("data", "sub", "b.bin"), "x".repeat(5_000))
        write(a, rootA.child("single.txt"), "one")

        val creator = ZipCreator(io = Dispatchers.Unconfined, bufferSize = 100)
        val plan = runBlocking { creator.plan(registry, listOf(rootA.child("data"), rootA.child("single.txt"))) }
        assertEquals(3, plan.files)
        assertEquals("привіт".toByteArray().size + 5_000L + 3, plan.totalBytes)
        runBlocking { creator.create(registry, plan, a, rootA.child("out.zip")) }
        assertEquals(listOf("data", "out.zip", "single.txt"), names(a, rootA))

        val result = extract(rootA.child("out.zip"))
        assertTrue(result.failures.isEmpty())
        assertEquals(3, result.files)
        val out = rootB.child("out")
        assertEquals("привіт", read(b, out.resolve("data", "файл №1.txt")))
        assertEquals("x".repeat(5_000), read(b, out.resolve("data", "sub", "b.bin")))
        assertEquals("one", read(b, out.child("single.txt")))
        assertEquals(FileKind.Directory, runBlocking { b.stat(out.resolve("data", "порожня")).kind })
    }

    @Test
    fun creatorRenamesCollidingTopLevelNames() {
        runBlocking { a.createDirectory(rootA.child("x")) }
        write(a, rootA.child("f.txt"), "1")
        write(a, rootA.resolve("x", "f.txt"), "2")
        val plan = runBlocking { ZipCreator().plan(registry, listOf(rootA.child("f.txt"), rootA.resolve("x", "f.txt"))) }
        assertEquals(listOf("f.txt", "f (1).txt"), plan.items.map { it.entryName })
    }

    @Test
    fun zipSlipEntriesAreRejectedAndNothingEscapesTheTarget() {
        writeBytes(
            a,
            rootA.child("evil.zip"),
            zipBytes("../evil.txt" to "pwn".toByteArray(), "/abs.txt" to "pwn".toByteArray(), "ok/fine.txt" to "fine".toByteArray()),
        )
        val result = extract(rootA.child("evil.zip"))
        assertEquals(1, result.files)
        assertEquals(2, result.failures.size)
        assertTrue(result.failures.all { it.second is UnsafeEntryException })
        assertEquals(listOf("out"), names(b, rootB), "nothing may appear next to the target folder")
        assertEquals(listOf("ok"), names(b, rootB.child("out")))
    }

    @Test
    fun aHighCompressionRatioIsTreatedAsAZipBombAndCleanedUp() {
        writeBytes(a, rootA.child("bomb.zip"), zipBytes("zeros.bin" to ByteArray(2_000_000)))
        val limits = ExtractLimits(maxRatio = 10, ratioCheckAfterBytes = 1_000)
        assertFailsWith<ArchiveLimitException> { extract(rootA.child("bomb.zip"), limits) }
        assertEquals(emptyList(), names(b, rootB), "partial output must be removed")
    }

    @Test
    fun tooManyEntriesAndTooMuchDataAreRejected() {
        writeBytes(a, rootA.child("many.zip"), zipBytes(*(1..5).map { "f$it" to "x".toByteArray() }.toTypedArray()))
        assertFailsWith<ArchiveLimitException> { extract(rootA.child("many.zip"), ExtractLimits(maxEntries = 3)) }
        assertEquals(emptyList(), names(b, rootB))

        writeBytes(a, rootA.child("big.zip"), zipBytes("f" to ByteArray(10_000) { it.toByte() }))
        assertFailsWith<ArchiveLimitException> { extract(rootA.child("big.zip"), ExtractLimits(maxTotalBytes = 1_000)) }
        assertEquals(emptyList(), names(b, rootB))
    }

    @Test
    fun aTruncatedArchiveFailsCleanlyAndRemovesPartialOutput() {
        val full = zipBytes("a.bin" to ByteArray(20_000) { (it * 7).toByte() }, "b.bin" to ByteArray(20_000) { (it * 3).toByte() })
        writeBytes(a, rootA.child("cut.zip"), full.copyOf(full.size / 2))
        assertFailsWith<CorruptArchiveException> { extract(rootA.child("cut.zip")) }
        assertEquals(emptyList(), names(b, rootB))
    }

    @Test
    fun duplicateEntriesAreReportedAndTheFirstWins() {
        // ZipOutputStream забороняє дублікати, тому створюємо різні імена однакової довжини й підміняємо їх у байтах.
        val bytes = zipBytes("same.txt" to "first".toByteArray(), "samX.txt" to "second".toByteArray())
        writeBytes(a, rootA.child("dup.zip"), replaceAll(bytes, "samX.txt".toByteArray(), "same.txt".toByteArray()))
        val result = extract(rootA.child("dup.zip"))
        assertEquals(1, result.files)
        assertEquals(1, result.failures.size)
        assertTrue(result.failures.single().second is StorageError.AlreadyExists)
        assertEquals("first", read(b, rootB.resolve("out", "same.txt")))
    }

    @Test
    fun extractionRefusesAnExistingTargetFolder() {
        writeBytes(a, rootA.child("ok.zip"), zipBytes("f" to "x".toByteArray()))
        runBlocking { b.createDirectory(rootB.child("out")) }
        write(b, rootB.resolve("out", "keep.txt"), "mine")
        assertFailsWith<StorageError.AlreadyExists> { extract(rootA.child("ok.zip")) }
        assertEquals("mine", read(b, rootB.resolve("out", "keep.txt")), "an existing folder must not be touched")
    }

    @Test
    fun cancellingExtractionRemovesThePartialOutput() {
        writeBytes(a, rootA.child("big.zip"), zipBytes("big.bin" to ByteArray(300_000).also { java.util.Random(1).nextBytes(it) }))
        class Slow(private val inner: StorageProvider) : StorageProvider by inner {
            override suspend fun openRead(path: StoragePath, offset: Long): InputStream {
                val real = inner.openRead(path, offset)
                return object : InputStream() {
                    override fun read(): Int = real.read()
                    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                        Thread.sleep(2)
                        return real.read(buffer, off, minOf(len, 64))
                    }
                    override fun close() = real.close()
                }
            }
        }
        runBlocking {
            val job = async(Dispatchers.Default) {
                ZipExtractor(bufferSize = 64).extract(Slow(a), rootA.child("big.zip"), ZipExtractor.ExtractTarget(b, rootB.child("out")))
            }
            delay(100)
            assertFalse(job.isCompleted, "the extraction must still be running when it is cancelled")
            job.cancel()
            runCatching { job.await() }
        }
        assertEquals(emptyList(), names(b, rootB), "cancelled extraction must clean up")
    }

    @Test
    fun aFailingSourceDuringCompressionLeavesNoTemporaryFile() {
        write(a, rootA.child("f.txt"), "x".repeat(1_000))
        class Broken(private val inner: StorageProvider) : StorageProvider by inner {
            override suspend fun openRead(path: StoragePath, offset: Long): InputStream =
                throw StorageError.AccessDenied(path)
        }
        val broken = Broken(a)
        val plan = runBlocking { ZipCreator().plan({ broken }, listOf(rootA.child("f.txt"))) }
        assertFailsWith<StorageError.AccessDenied> {
            runBlocking { ZipCreator().create({ broken }, plan, a, rootA.child("out.zip")) }
        }
        assertEquals(listOf("f.txt"), names(a, rootA))
        assertFalse(exists(a, rootA.child("out.zip")))
    }
}
