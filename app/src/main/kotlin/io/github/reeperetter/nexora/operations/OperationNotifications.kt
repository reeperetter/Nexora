package io.github.reeperetter.nexora.operations

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.nexora.core.operations.JobStatus
import dev.nexora.core.operations.Operation
import dev.nexora.core.operations.OperationJob
import dev.nexora.core.operations.fraction
import io.github.reeperetter.nexora.R

/** Сповіщення foreground-служби: перелік активних завдань і прогрес виконуваного. */
class OperationNotifications(private val context: Context) {

    private val manager: NotificationManager = context.getSystemService(NotificationManager::class.java)

    fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.operations_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    fun update(jobs: List<OperationJob>) {
        manager.notify(NOTIFICATION_ID, build(jobs))
    }

    fun build(jobs: List<OperationJob>): Notification {
        val active = jobs.filter { it.isActive }
        val current = active.firstOrNull { it.status == JobStatus.Running } ?: active.firstOrNull()
        val label = current?.let { context.getString(labelRes(it.operation)) }.orEmpty()
        val fraction = current?.progress?.fraction

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(context.getString(R.string.operations_notification_title, active.size))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(0, context.getString(R.string.action_cancel), cancelIntent())

        if (fraction != null) {
            val percent = (fraction * 100).toInt()
            builder.setContentText(context.getString(R.string.operations_notification_text, label, percent))
            builder.setProgress(100, percent, false)
        } else {
            builder.setContentText(context.getString(R.string.operations_notification_waiting, label))
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun cancelIntent(): PendingIntent {
        val intent = Intent(context, OperationService::class.java).setAction(OperationService.ACTION_CANCEL_ALL)
        return PendingIntent.getService(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        const val CHANNEL_ID = "file_operations"
        const val NOTIFICATION_ID = 1001

        fun labelRes(operation: Operation): Int = when (operation) {
            is Operation.Copy -> R.string.operation_copy
            is Operation.Move -> R.string.operation_move
            is Operation.Delete -> R.string.operation_delete
            is Operation.Compress -> R.string.operation_compress
            is Operation.Extract -> R.string.operation_extract
        }
    }
}
