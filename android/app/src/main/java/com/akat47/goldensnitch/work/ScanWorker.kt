package com.akat47.goldensnitch.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.akat47.goldensnitch.data.ScanRepository
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.live.LiveHub
import com.akat47.goldensnitch.notify.AlertEngine
import com.akat47.goldensnitch.paper.PaperTrader
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Runs about every 15 minutes (Android's minimum for periodic work):
 *  - 09:00–09:29 IST: pre-builds today's intraday universe
 *  - 09:30–14:45 IST: momentum scan + STRONG / TRIGGER alerts (Yahoo),
 *    skipped while the market-hours scanner (or a scan from the app) is running —
 *    this is the backup for when that scanner couldn't start
 *  - after 16:00 IST: one golden-cross scan per day + fresh-cross alerts
 * Each run does at most one long job, so it stays inside WorkManager's
 * 10-minute limit. Weekends are skipped; on holidays scans find no candles.
 */
class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = Store.get(ctx)
        val settings = store.settings.value
        // Backup settlement of paper trades if the market-hours scanner isn't running.
        if (PaperTrader.hasActive(ctx) && !LiveHub.status.value.active) {
            runCatching { PaperTrader.update(ctx) }
        }
        if (!settings.background) return Result.success()

        val now = System.currentTimeMillis()
        if (!Ist.isWeekday(now)) return Result.success()
        val mins = Ist.minsOf(now)
        val today = Ist.dateStr(now)
        val repo = ScanRepository(ctx)
        val wantsIntraday = settings.alertStrong || settings.alertTrigger

        // The live scanner covers market hours on its own; a recent live scan means it's alive.
        val lastLive = store.intraday.value?.takeIf { it.isLive }?.atMs ?: 0L
        val liveRunning = LiveHub.status.value.active || now - lastLive < 12 * 60_000L || ScanJobs.intradayBusy

        return try {
            if (wantsIntraday && !liveRunning && mins in (9 * 60) until Intraday.NO_TRADE_END && store.universeForToday(now) == null) {
                repo.buildUniverse()
                return Result.success()
            }
            if (wantsIntraday && !liveRunning && mins in Intraday.NO_TRADE_END..Intraday.NEW_ENTRY_CUTOFF) {
                val universe = store.universeForToday(now)
                if (universe == null) {
                    // Building takes a few minutes; scan on the next run instead of risking the time limit.
                    repo.buildUniverse()
                    return Result.success()
                }
                if (universe.stocks.isNotEmpty()) {
                    val scan = repo.intradayScan(universe)
                    AlertEngine.onIntraday(ctx, scan)
                }
            }
            val goldenFresh = !ScanJobs.goldenStale(store.golden.value?.atMs, now)
            if ((settings.alertGolden || settings.alertNearing) && mins >= ScanJobs.GOLDEN_AFTER_MINS && store.lastGoldenAutoDate != today && !goldenFresh && !ScanJobs.goldenBusy) {
                val scan = repo.goldenScan()
                if (scan.results.isNotEmpty()) {
                    store.lastGoldenAutoDate = today
                    AlertEngine.onGolden(ctx, scan)
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val NAME = "goldensnitch-scans"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<ScanWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
