package io.github.reeperetter.nexora.operations

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.nexora.core.operations.OperationQueue
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground-служба, що тримає процес живим, поки в черзі є активні завдання (розділ 8.5 ТЗ).
 *
 * Саму роботу виконує [OperationQueue], служба лише показує сповіщення й зупиняється, коли черга спорожніє.
 * Тип `dataSync` на Android 15 має ліміт часу; після спрацювання [onTimeout] завдання скасовуються,
 * бо призупинення з продовженням з'явиться на Етапі 2.
 */
@AndroidEntryPoint
class OperationService : Service() {

    @Inject
    lateinit var queue: OperationQueue

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var notifications: OperationNotifications
    private var observing: Job? = null

    @Volatile
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = OperationNotifications(this)
        notifications.ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        // Після startForegroundService() сповіщення треба показати протягом кількох секунд.
        ServiceCompat.startForeground(
            this,
            OperationNotifications.NOTIFICATION_ID,
            notifications.build(queue.jobs.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (intent?.action == ACTION_CANCEL_ALL) queue.cancelAll()

        if (observing == null) {
            observing = scope.launch {
                queue.jobs.collect { jobs ->
                    if (jobs.none { it.isActive }) {
                        // stopSelf(startId) не зупинить службу, якщо тим часом надійшла нова команда
                        stopSelf(latestStartId)
                    } else {
                        notifications.update(jobs)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: система вичерпала ліміт часу для `dataSync`; потрібно негайно зупинитися. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        queue.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL_ALL = "io.github.reeperetter.nexora.action.CANCEL_ALL"
    }
}
