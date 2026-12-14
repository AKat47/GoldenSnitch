package com.akat47.goldensnitch.live

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.akat47.goldensnitch.notify.Notifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the live scanner running during market hours with a quiet ongoing
 * notification. Uses the "specialUse" type because Android 15 caps
 * "dataSync" services at 6 hours a day, and the session is 6¼ hours.
 */
class LiveService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var engine: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            LiveScheduler.markStoppedToday(this)
            stopSelf()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, Notifier.LIVE_ID, Notifier.liveNotification(this, LiveHub.status.value), type)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (engine?.isActive != true) {
            acquireWakeLock()
            engine = scope.launch {
                val notifier = launch {
                    LiveHub.status.collectLatest { Notifier.updateLive(this@LiveService, it) }
                }
                try {
                    LiveEngine(applicationContext).run()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LiveHub.set(LiveStatus(LiveState.ERROR, "Live scanner stopped: ${e.message ?: e.javaClass.simpleName}"))
                } finally {
                    notifier.cancel()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        engine?.cancel()
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        val s = LiveHub.status.value
        if (s.active) LiveHub.set(s.copy(state = LiveState.STOPPED, message = "Stopped"))
        LiveScheduler.scheduleNext(applicationContext)
        super.onDestroy()
    }

    /** Candles must close on time even with the screen off. Released by 15:40 at the latest. */
    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GoldenSnitch:live").apply {
            setReferenceCounted(false)
            acquire(7 * 60 * 60_000L)
        }
    }

    companion object {
        private const val ACTION_STOP = "com.akat47.goldensnitch.live.STOP"

        /** Starts the service. Only call from the foreground or an exact alarm. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, LiveService::class.java))
            true
        } catch (e: IllegalStateException) {
            // includes ForegroundServiceStartNotAllowedException (Android 12+)
            false
        } catch (e: SecurityException) {
            false
        }

        fun stopPendingIntent(context: Context): android.app.PendingIntent =
            android.app.PendingIntent.getService(
                context, 7_200, Intent(context, LiveService::class.java).setAction(ACTION_STOP),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )

        fun stop(context: Context) {
            context.stopService(Intent(context, LiveService::class.java))
        }
    }
}
