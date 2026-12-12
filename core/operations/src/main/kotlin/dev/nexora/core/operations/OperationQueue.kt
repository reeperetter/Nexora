package dev.nexora.core.operations

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@JvmInline
value class JobId(val value: Long)

enum class JobStatus { Queued, Running, Succeeded, CompletedWithErrors, Failed, Cancelled }

/** Знімок завдання черги для інтерфейсу й сповіщення. */
data class OperationJob(
    val id: JobId,
    val operation: Operation,
    val status: JobStatus,
    val progress: OperationProgress? = null,
    val failedItems: Int = 0,
    val skippedItems: Int = 0,
    val result: OperationResult? = null,
    /** Помилка, що зупинила всю операцію (наприклад, [dev.nexora.core.model.StorageError.InsufficientSpace]). */
    val error: Throwable? = null,
) {
    val isActive: Boolean get() = status == JobStatus.Queued || status == JobStatus.Running
}

/** Частка виконання від 0 до 1; `null`, якщо обсяг ще невідомий. */
val OperationProgress.fraction: Float?
    get() = when {
        totalBytes > 0 -> (processedBytes.toDouble() / totalBytes).coerceIn(0.0, 1.0).toFloat()
        totalFiles > 0 -> (processedFiles.toDouble() / totalFiles).coerceIn(0.0, 1.0).toFloat()
        else -> null
    }

/**
 * Послідовна черга файлових операцій (розділ 8.1 ТЗ): завдання виконуються по одному в порядку додавання.
 *
 * Черга не залежить від Android. Служба й ViewModel лише спостерігають [jobs] та викликають
 * [enqueue] і [cancel]. [scope] має жити стільки ж, скільки застосунок (наприклад, із `SupervisorJob`).
 */
class OperationQueue(
    private val engine: OperationEngine,
    private val scope: CoroutineScope,
) {
    private val state = MutableStateFlow<List<OperationJob>>(emptyList())
    val jobs: StateFlow<List<OperationJob>> = state.asStateFlow()

    private val pending = Channel<JobId>(Channel.UNLIMITED)
    private val running = ConcurrentHashMap<JobId, Job>()
    private val cancelRequested = ConcurrentHashMap.newKeySet<JobId>()
    private val nextId = AtomicLong(1)

    init {
        scope.launch {
            for (id in pending) execute(id)
        }
    }

    fun enqueue(operation: Operation): JobId {
        val id = JobId(nextId.getAndIncrement())
        state.update { it + OperationJob(id, operation, JobStatus.Queued) }
        pending.trySend(id)
        return id
    }

    /** Скасовує завдання: у черзі воно не запуститься, виконуване зупиняється й прибирає тимчасові файли. */
    fun cancel(id: JobId) {
        cancelRequested += id
        change(id) { if (it.status == JobStatus.Queued) it.copy(status = JobStatus.Cancelled) else it }
        running[id]?.cancel()
    }

    fun cancelAll() {
        state.value.filter { it.isActive }.forEach { cancel(it.id) }
    }

    /** Прибирає з переліку завершені, невдалі та скасовані завдання. */
    fun clearFinished() {
        state.update { list -> list.filter { it.isActive } }
    }

    private fun change(id: JobId, transform: (OperationJob) -> OperationJob) {
        state.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private suspend fun execute(id: JobId) {
        val job = state.value.firstOrNull { it.id == id } ?: return
        if (job.status != JobStatus.Queued) return // скасовано, поки чекало
        change(id) { it.copy(status = JobStatus.Running) }

        val worker = scope.launch(start = CoroutineStart.LAZY) {
            try {
                engine.execute(job.operation).collect { event ->
                    when (event) {
                        is OperationEvent.Progress -> change(id) { it.copy(progress = event.progress) }
                        is OperationEvent.ItemFailed -> change(id) { it.copy(failedItems = it.failedItems + 1) }
                        is OperationEvent.ItemSkipped -> change(id) { it.copy(skippedItems = it.skippedItems + 1) }
                        is OperationEvent.Finished -> change(id) {
                            it.copy(
                                status = if (event.result.isSuccess) JobStatus.Succeeded else JobStatus.CompletedWithErrors,
                                result = event.result,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                change(id) { it.copy(status = JobStatus.Cancelled) }
                throw e
            } catch (e: Throwable) {
                change(id) { it.copy(status = JobStatus.Failed, error = e) }
            }
        }
        running[id] = worker
        if (id in cancelRequested) worker.cancel()
        worker.start()
        worker.join()
        running.remove(id)
        cancelRequested.remove(id)
        // Якщо працівник скасовано до старту, його тіло не виконалося: фіксуємо стан тут.
        change(id) { if (it.status == JobStatus.Running) it.copy(status = JobStatus.Cancelled) else it }
    }
}
