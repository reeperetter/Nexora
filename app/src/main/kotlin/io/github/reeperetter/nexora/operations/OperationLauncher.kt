package io.github.reeperetter.nexora.operations

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.nexora.core.operations.JobId
import dev.nexora.core.operations.Operation
import dev.nexora.core.operations.OperationQueue
import javax.inject.Inject
import javax.inject.Singleton

/** Додає операцію в чергу й гарантує, що працює foreground-служба. Викликати з дії користувача на передньому плані. */
@Singleton
class OperationLauncher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val queue: OperationQueue,
) {
    fun enqueue(operation: Operation): JobId {
        val id = queue.enqueue(operation)
        ContextCompat.startForegroundService(context, Intent(context, OperationService::class.java))
        return id
    }
}
