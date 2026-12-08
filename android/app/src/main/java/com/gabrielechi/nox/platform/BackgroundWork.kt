package com.gabrielechi.nox.platform

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gabrielechi.nox.NoxApplication
import java.util.concurrent.TimeUnit

/**
 * What keeps NOX receiving while it is not on screen. With "background connection" on, a foreground service (with a
 * silent notification) keeps the process, and so the real-time connection, alive; in every case a periodic job asks
 * the open session to fetch new messages when Android wakes the app.
 */
object BackgroundWork {
    private const val PERIODIC_CHECK = "nox-message-check"

    fun sessionStarted(context: Context, keepConnected: Boolean) {
        val work = WorkManager.getInstance(context)
        work.enqueueUniquePeriodicWork(
            PERIODIC_CHECK,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MessageCheckWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
        val service = Intent(context, RealtimeService::class.java)
        if (keepConnected) {
            runCatching { ContextCompat.startForegroundService(context, service) }
        } else {
            context.stopService(service)
        }
    }

    fun sessionEnded(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_CHECK)
        context.stopService(Intent(context, RealtimeService::class.java))
    }
}

/** Keeps the process alive while signed in, so the session's real-time connection stays open. */
class RealtimeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as NoxApplication
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        ServiceCompat.startForeground(this, Notifier.SERVICE_NOTIFICATION_ID, app.graph.notifier.serviceNotification(), type)
        if (app.graph.sessions.active == null) {
            // Restarted by the system after the process died: there is no session to keep alive.
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }
}

/** Periodic check: the open session fetches what the real-time connection may have missed. */
class MessageCheckWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as NoxApplication
        val session = app.graph.sessions.active ?: return Result.success()
        return runCatching { session.chat.receive() }.fold({ Result.success() }, { Result.retry() })
    }
}
