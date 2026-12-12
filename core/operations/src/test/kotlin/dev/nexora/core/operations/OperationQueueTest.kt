package dev.nexora.core.operations

import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import dev.nexora.core.storage.StorageProvider
import dev.nexora.core.storage.WriteMode
import dev.nexora.core.storage.testing.InMemoryStorageProvider
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class OperationQueueTest {
    private val aId = ProviderId("a")
    private val bId = ProviderId("b")
    private val a = InMemoryStorageProvider(aId)
    private val b = InMemoryStorageProvider(bId)
    private val rootA = StoragePath(aId)
    private val rootB = StoragePath(bId)

    /** Повільне читання, щоб завдання встигало побути в стані Running. */
    private class SlowReads(private val inner: StorageProvider) : StorageProvider by inner {
        override suspend fun openRead(path: StoragePath, offset: Long): InputStream {
            val real = inner.openRead(path, offset)
            return object : InputStream() {
                override fun read(): Int = real.read()
                override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                    Thread.sleep(2)
                    return real.read(buffer, off, minOf(len, 16))
                }
                override fun close() = real.close()
            }
        }
    }

    private fun write(provider: StorageProvider, path: StoragePath, text: String) = runBlocking {
        provider.openWrite(path, WriteMode.Overwrite).use { it.write(text.toByteArray()) }
    }

    private fun names(provider: StorageProvider, dir: StoragePath): List<String> = runBlocking {
        provider.list(dir).toList().flatten().map { it.name }.sorted()
    }

    private fun withQueue(vararg providers: StorageProvider, block: suspend (OperationQueue) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val engine = OperationEngine(
                providers = { id -> providers.firstOrNull { it.id == id } },
                bufferSize = 16,
                progressStepBytes = 1,
            )
            runBlocking { withTimeout(20_000) { block(OperationQueue(engine, scope)) } }
        } finally {
            scope.cancel()
        }
    }

    private suspend fun OperationQueue.awaitStatus(id: JobId, status: JobStatus): OperationJob =
        jobs.first { list -> list.any { it.id == id && it.status == status } }.first { it.id == id }

    @Test
    fun runsAJobToCompletion() = withQueue(a, b) { queue ->
        write(a, rootA.child("f"), "hello")
        val id = queue.enqueue(Operation.Copy(listOf(rootA.child("f")), rootB))
        val job = queue.awaitStatus(id, JobStatus.Succeeded)
        assertTrue(job.result!!.isSuccess)
        assertEquals(listOf("f"), names(b, rootB))
        assertFalse(queue.jobs.value.any { it.isActive })
    }

    @Test
    fun runsJobsOneAtATimeInOrder() {
        // StateFlow зливає проміжні знімки, тому порядок перевіряємо за журналом читання джерела.
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        class Recording(private val inner: StorageProvider) : StorageProvider by inner {
            override suspend fun openRead(path: StoragePath, offset: Long): InputStream {
                val real = inner.openRead(path, offset)
                log += "start ${path.name}"
                return object : InputStream() {
                    override fun read(): Int = real.read()
                    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                        Thread.sleep(2)
                        return real.read(buffer, off, minOf(len, 16))
                    }
                    override fun close() {
                        log += "end ${path.name}"
                        real.close()
                    }
                }
            }
        }
        withQueue(Recording(a), b) { queue ->
            write(a, rootA.child("f1"), "x".repeat(300))
            write(a, rootA.child("f2"), "y".repeat(300))
            queue.enqueue(Operation.Copy(listOf(rootA.child("f1")), rootB))
            val second = queue.enqueue(Operation.Copy(listOf(rootA.child("f2")), rootB))
            queue.awaitStatus(second, JobStatus.Succeeded)
        }
        assertEquals(listOf("start f1", "end f1", "start f2", "end f2"), log.toList())
    }

    @Test
    fun cancellingAQueuedJobPreventsItFromRunning() = withQueue(SlowReads(a), b) { queue ->
        write(a, rootA.child("big"), "x".repeat(2_000))
        write(a, rootA.child("small"), "y")
        val blocker = queue.enqueue(Operation.Copy(listOf(rootA.child("big")), rootB))
        val victim = queue.enqueue(Operation.Copy(listOf(rootA.child("small")), rootB))
        queue.cancel(victim)
        queue.awaitStatus(blocker, JobStatus.Succeeded)
        queue.awaitStatus(victim, JobStatus.Cancelled)
        assertEquals(listOf("big"), names(b, rootB))
    }

    @Test
    fun cancellingARunningJobStopsItAndRemovesTemporaryFiles() = withQueue(SlowReads(a), b) { queue ->
        write(a, rootA.child("big"), "x".repeat(4_000))
        val id = queue.enqueue(Operation.Copy(listOf(rootA.child("big")), rootB))
        queue.jobs.first { list -> list.any { it.id == id && it.progress != null } }
        queue.cancel(id)
        queue.awaitStatus(id, JobStatus.Cancelled)
        assertEquals(emptyList(), names(b, rootB), "no partial or temporary file may remain")
    }

    @Test
    fun aJobThatCannotStartIsMarkedFailedWithItsError() = withQueue(a, b) { queue ->
        class Tiny(private val inner: StorageProvider) : StorageProvider by inner {
            override suspend fun freeSpaceBytes(path: StoragePath): Long? = 1L
        }
        write(a, rootA.child("big"), "0123456789")
        val tinyQueue = OperationQueue(
            OperationEngine({ id -> if (id == bId) Tiny(b) else a }),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        val id = tinyQueue.enqueue(Operation.Copy(listOf(rootA.child("big")), rootB))
        val job = tinyQueue.awaitStatus(id, JobStatus.Failed)
        assertTrue(job.error is StorageError.InsufficientSpace)
        assertNull(job.result)
    }

    @Test
    fun reportsPerItemErrorsAsCompletedWithErrors() = withQueue(a, b) { queue ->
        write(a, rootA.child("f"), "new")
        write(b, rootB.child("f"), "old")
        val id = queue.enqueue(Operation.Copy(listOf(rootA.child("f")), rootB, ConflictPolicy.Fail))
        val job = queue.awaitStatus(id, JobStatus.CompletedWithErrors)
        assertEquals(1, job.failedItems)
        assertEquals(1, job.result!!.failed.size)
    }

    @Test
    fun clearFinishedKeepsOnlyActiveJobs() = withQueue(a, b) { queue ->
        write(a, rootA.child("f"), "x")
        val id = queue.enqueue(Operation.Copy(listOf(rootA.child("f")), rootB))
        queue.awaitStatus(id, JobStatus.Succeeded)
        queue.clearFinished()
        assertTrue(queue.jobs.value.isEmpty())
    }

    @Test
    fun progressFractionUsesBytesThenFiles() {
        val p = OperationProgress(processedBytes = 25, totalBytes = 100, processedFiles = 1, totalFiles = 2, current = null)
        assertEquals(0.25f, p.fraction)
        assertEquals(0.5f, p.copy(totalBytes = 0, processedBytes = 0).fraction)
        assertNull(p.copy(totalBytes = 0, totalFiles = 0).fraction)
        assertEquals(1f, p.copy(processedBytes = 500).fraction)
    }
}
