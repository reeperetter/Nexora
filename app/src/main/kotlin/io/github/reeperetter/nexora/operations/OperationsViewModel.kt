package io.github.reeperetter.nexora.operations

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.nexora.core.operations.JobId
import dev.nexora.core.operations.Operation
import dev.nexora.core.operations.OperationJob
import dev.nexora.core.operations.OperationQueue
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** Стан черги операцій для екранів: перелік завдань і дії над ними. */
@HiltViewModel
class OperationsViewModel @Inject constructor(
    private val launcher: OperationLauncher,
    private val queue: OperationQueue,
) : ViewModel() {

    val jobs: StateFlow<List<OperationJob>> = queue.jobs

    fun enqueue(operation: Operation): JobId = launcher.enqueue(operation)

    fun cancel(id: JobId) = queue.cancel(id)

    fun clearFinished() = queue.clearFinished()
}
