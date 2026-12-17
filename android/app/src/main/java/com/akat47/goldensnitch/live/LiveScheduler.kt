package com.akat47.goldensnitch.live

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.data.angel.CredentialStore
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist

/**
 * Starts the market-hours scanner (Angel One live, or Yahoo every 5 minutes)
 * at 09:00 IST on weekdays with an exact alarm
 * (one of the few ways Android lets an app start a foreground service from
 * the background) and re-arms itself for the next weekday.
 */
object LiveScheduler {

    const val START_MINS = 9 * 60          // 09:00 IST: login, universe, history before the open
    /** The live scanner stops at the 14:45 entry cut-off. */
    const val STOP_MINS = Intraday.NEW_ENTRY_CUTOFF + 1

    /** Angel One live prices: Live mode on and a complete login saved. */
    fun angelEnabled(context: Context): Boolean =
        Store.get(context).settings.value.liveMode && CredentialStore.get(context).load()?.complete == true

    /** The market-hours scanner runs with Auto-scan on (Yahoo prices) or Live mode on (Angel One). */
    fun enabled(context: Context): Boolean =
        Store.get(context).settings.value.autoScan || angelEnabled(context)

    fun inWindow(nowMs: Long = System.currentTimeMillis()): Boolean =
        Ist.isWeekday(nowMs) && Ist.minsOf(nowMs) in START_MINS until STOP_MINS

    private fun prefs(context: Context) = context.getSharedPreferences("live", Context.MODE_PRIVATE)

    /** "Stop for today" from the notification keeps it off until tomorrow. */
    fun markStoppedToday(context: Context) =
        prefs(context).edit().putString("stoppedDate", Ist.dateStr(System.currentTimeMillis())).apply()

    fun clearStopped(context: Context) = prefs(context).edit().remove("stoppedDate").apply()

    fun stoppedToday(context: Context): Boolean =
        prefs(context).getString("stoppedDate", null) == Ist.dateStr(System.currentTimeMillis())

    /** True when the live scanner should be running right now. */
    fun shouldRun(context: Context): Boolean =
        enabled(context) && inWindow() && !stoppedToday(context)

    /** Starts the service now if it should be running. Call from the foreground. */
    fun ensureRunning(context: Context) {
        if (shouldRun(context) && !LiveHub.status.value.active) LiveService.start(context)
    }

    /** Next weekday 09:00 IST strictly after [nowMs]. Exchange holidays are found out on the day. */
    fun nextStart(nowMs: Long): Long {
        val day = 86_400_000L
        val ist = nowMs + Ist.OFFSET_MS
        val midnightUtcOfIstDay = ist - Math.floorMod(ist, day) - Ist.OFFSET_MS
        var t = midnightUtcOfIstDay + START_MINS * 60_000L
        while (t <= nowMs || !Ist.isWeekday(t)) t += day
        return t
    }

    fun scheduleNext(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, LiveAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (!enabled(context)) {
            am.cancel(pi)
            return
        }
        val at = nextStart(System.currentTimeMillis())
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}

class LiveAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (LiveScheduler.shouldRun(context) && !LiveHub.status.value.active) {
            LiveService.start(context)
        }
        LiveScheduler.scheduleNext(context)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            LiveScheduler.scheduleNext(context)
        }
    }
}
