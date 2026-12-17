package com.akat47.goldensnitch.work

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.akat47.goldensnitch.notify.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/**
 * Keeps the app's process alive while a [ScanJobs] job runs, so closing or
 * swiping away the app doesn't kill a scan halfway. Shows the job's progress
 * and stops itself as soon as no job is running.
 */
class ScanService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    @Volatile private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL) ScanJobs.cancelAll()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            val golden = ScanJobs.intraday.value == null && ScanJobs.golden.value != null
            ServiceCompat.startForeground(
                this, Notifier.SCAN_ID,
                Notifier.scanNotification(this, ScanJobs.intraday.value ?: ScanJobs.golden.value, golden), type,
            )
        } catch (e: Exception) {
            // The job still runs; it just isn't protected if the app is closed.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (watcher?.isActive != true) {
            watcher = scope.launch {
                ScanJobs.intraday.combine(ScanJobs.golden) { a, b -> a to b }
                    .conflate()
                    .collect { (a, b) ->
                        if (a == null && b == null) {
                            // A newer start (a job begun meanwhile) keeps the service alive.
                            if (stopSelfResult(lastStartId)) return@collect
                        } else {
                            Notifier.updateScan(this@ScanService, a ?: b, a == null)
                            delay(1_000)    // progress ticks are frequent; one update a second is plenty
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val ACTION_CANCEL = "com.akat47.goldensnitch.scan.CANCEL"

        /** Call while a job is starting, from the app in the foreground. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, ScanService::class.java))
            true
        } catch (e: IllegalStateException) {
            false   // includes ForegroundServiceStartNotAllowedException (Android 12+)
        } catch (e: SecurityException) {
            false
        }

        fun cancelPendingIntent(context: Context): PendingIntent =
            PendingIntent.getService(
                context, 7_301, Intent(context, ScanService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
