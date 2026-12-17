package com.akat47.goldensnitch.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.akat47.goldensnitch.MainActivity
import com.akat47.goldensnitch.R
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.live.LiveService
import com.akat47.goldensnitch.live.LiveState
import com.akat47.goldensnitch.live.LiveStatus
import com.akat47.goldensnitch.JobState
import com.akat47.goldensnitch.work.ScanService

object Notifier {
    const val CH_INTRADAY = "intraday_signals"
    const val CH_GOLDEN = "golden_crosses"
    const val CH_LIVE = "live_scanner"
    const val CH_CHECKIN = "daily_checkin"
    const val CH_PAPER = "paper_trades"
    const val CHECKIN_ID = 3100
    const val LIVE_ID = 4000
    const val SCAN_ID = 4001
    private const val GROUP_INTRADAY = "intraday"

    const val EXTRA_TAB = "tab"
    const val EXTRA_TICKER = "ticker"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CH_INTRADAY, "Intraday signals", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "STRONG momentum signals and BUY/SELL entry triggers"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_GOLDEN, "Golden crosses", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Fresh 50/200-day golden crosses after market close"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_PAPER, "Paper trades", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Fills, targets, stops and the end-of-day result of the automatic paper trades"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_CHECKIN, "Daily check-in", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "One notification after the first scan of each trading day, so you know scanning is running"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_LIVE, "Scanner status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Quiet ongoing notification while the market-hours auto-scan or a scan you started is running"
                setShowBadge(false)
            }
        )
    }

    /** The ongoing notification of the live scanner service. */
    fun liveNotification(context: Context, s: LiveStatus): android.app.Notification {
        val text = when (s.state) {
            LiveState.LIVE -> buildString {
                append(if (s.isYahoo) "${s.stocks} stocks every 5 min" else "Streaming ${s.stocks} stocks")
                if (s.lastScanMs > 0) append(" · scan ${Ist.hhmm(s.lastScanMs)} · ${s.signals} signals")
                else if (s.isYahoo) append(" · first scan 09:35")
            }
            LiveState.OFF -> "Starting…"
            else -> s.message.ifBlank { s.state.label }
        }
        return NotificationCompat.Builder(context, CH_LIVE)
            .setSmallIcon(R.drawable.ic_stat_snitch)
            .setColor(0xFFC9930B.toInt())
            .setContentTitle(
                when {
                    s.state == LiveState.LIVE && s.isYahoo -> "Auto-scan · on"
                    s.state == LiveState.LIVE -> "Live · Angel One"
                    s.isYahoo -> "Auto-scan · ${s.state.label.lowercase()}"
                    else -> "Live scanner · ${s.state.label.lowercase()}"
                }
            )
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context, "intraday", null, 7_100))
            .addAction(0, "Stop for today", LiveService.stopPendingIntent(context))
            .build()
    }

    @SuppressLint("MissingPermission")
    fun updateLive(context: Context, s: LiveStatus) {
        if (!hasPermission(context)) return
        try {
            NotificationManagerCompat.from(context).notify(LIVE_ID, liveNotification(context, s))
        } catch (e: SecurityException) {
        }
    }

    /** Progress notification while a scan runs with the app closed. */
    fun scanNotification(context: Context, job: JobState?, golden: Boolean): android.app.Notification {
        val p = job?.progress
        return NotificationCompat.Builder(context, CH_LIVE)
            .setSmallIcon(R.drawable.ic_stat_snitch)
            .setColor(0xFFC9930B.toInt())
            .setContentTitle(job?.label ?: "Scanning…")
            .setContentText(
                if (p != null && p.total > 0) "${p.done} of ${p.total} · ${p.found} found" else "Keeps going if you close the app"
            )
            .setProgress(p?.total ?: 0, p?.done ?: 0, p == null || p.total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context, if (golden) "golden" else "intraday", null, 7_300))
            .addAction(0, "Cancel", ScanService.cancelPendingIntent(context))
            .build()
    }

    fun updateScan(context: Context, job: JobState?, golden: Boolean) {
        if (!hasPermission(context)) return
        try {
            NotificationManagerCompat.from(context).notify(SCAN_ID, scanNotification(context, job, golden))
        } catch (e: SecurityException) {
        }
    }

    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun enabled(context: Context): Boolean =
        hasPermission(context) && NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun openApp(context: Context, tab: String, ticker: String?, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_TAB, tab)
            .putExtra(EXTRA_TICKER, ticker)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Posts one notification; silently does nothing without permission. */
    @SuppressLint("MissingPermission")
    fun post(
        context: Context,
        id: Int,
        channel: String,
        title: String,
        body: String,
        tab: String,
        ticker: String? = null,
        lines: List<String> = emptyList(),
        group: Boolean = false,
    ) {
        if (!hasPermission(context)) return
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_snitch)
            .setColor(0xFFC9930B.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openApp(context, tab, ticker, id))
            .setPriority(
                if (channel == CH_INTRADAY) NotificationCompat.PRIORITY_HIGH
                else NotificationCompat.PRIORITY_DEFAULT
            )
        if (lines.isNotEmpty()) {
            val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
            lines.take(7).forEach { style.addLine(it) }
            if (lines.size > 7) style.setSummaryText("+${lines.size - 7} more")
            builder.setStyle(style)
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
        }
        if (group) builder.setGroup(GROUP_INTRADAY)
        try {
            NotificationManagerCompat.from(context).notify(id, builder.build())
        } catch (e: SecurityException) {
            // permission revoked between the check and the call
        }
    }

    /** Collapses several intraday alerts into one group on the shade. */
    @SuppressLint("MissingPermission")
    fun postIntradaySummary(context: Context, count: Int) {
        if (!hasPermission(context) || count < 2) return
        val summary = NotificationCompat.Builder(context, CH_INTRADAY)
            .setSmallIcon(R.drawable.ic_stat_snitch)
            .setColor(0xFFC9930B.toInt())
            .setContentTitle("$count new intraday signals")
            .setGroup(GROUP_INTRADAY)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setContentIntent(openApp(context, "intraday", null, 7_001))
            .build()
        try {
            NotificationManagerCompat.from(context).notify(7_001, summary)
        } catch (e: SecurityException) {
        }
    }
}
