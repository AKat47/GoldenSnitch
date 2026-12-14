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

object Notifier {
    const val CH_INTRADAY = "intraday_signals"
    const val CH_GOLDEN = "golden_crosses"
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
