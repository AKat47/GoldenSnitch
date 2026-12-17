package com.akat47.goldensnitch.work

import android.content.Context
import com.akat47.goldensnitch.JobState
import com.akat47.goldensnitch.data.ScanRepository
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.notify.AlertEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Runs the scans the user starts, and the app's own auto-scans, outside the
 * screen's lifetime. Closing the app no longer cancels a scan halfway: the
 * job keeps going under [ScanService]'s notification and saves its result to
 * [Store], so it is there the next time the app opens.
 */
object ScanJobs {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _intraday = MutableStateFlow<JobState?>(null)
    /** Universe build or intraday scan in progress. */
    val intraday: StateFlow<JobState?> = _intraday.asStateFlow()

    private val _golden = MutableStateFlow<JobState?>(null)
    /** Golden-cross scan in progress. */
    val golden: StateFlow<JobState?> = _golden.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    /** A finished job's note ("140 stocks qualify…"), kept until the app shows it. */
    val message: StateFlow<String?> = _message.asStateFlow()

    fun consumeMessage() { _message.value = null }

    @Volatile private var intradayWork: Job? = null
    @Volatile private var goldenWork: Job? = null

    val intradayBusy: Boolean get() = intradayWork?.isActive == true
    val goldenBusy: Boolean get() = goldenWork?.isActive == true
    val busy: Boolean get() = intradayBusy || goldenBusy

    @Synchronized
    fun buildUniverse(context: Context, quiet: Boolean = false): Boolean {
        if (intradayBusy) return false
        val app = context.applicationContext
        val label = "Building today's universe…"
        intradayWork = launchJob(app, _intraday, label, quiet, "Couldn't build the universe — check your connection") { report ->
            val u = ScanRepository(app).buildUniverse { p -> report(JobState(label, p)) }
            "${u.stocks.size} stocks qualify for intraday today"
        }
        return true
    }

    /** Builds today's universe first if it isn't there yet. */
    @Synchronized
    fun scanIntraday(context: Context, quiet: Boolean = false): Boolean {
        if (intradayBusy) return false
        val app = context.applicationContext
        val store = Store.get(app)
        intradayWork = launchJob(app, _intraday, "Scanning…", quiet, "Scan failed — check your connection") { report ->
            val repo = ScanRepository(app)
            val universe = store.universeForToday() ?: run {
                val label = "Building today's universe…"
                report(JobState(label))
                repo.buildUniverse { p -> report(JobState(label, p)) }
            }
            if (universe.stocks.isEmpty()) return@launchJob "No stocks qualified today — try again later"
            val label = "Scanning ${universe.stocks.size} stocks…"
            report(JobState(label))
            val scan = repo.intradayScan(universe) { p -> report(JobState(label, p)) }
            if (scan.noTradeWindow) return@launchJob "09:15–09:30 is the no-trade window — signals start at 09:30"
            AlertEngine.onIntraday(app, scan)
            if (scan.failed > scan.scanned / 3 && scan.scanned > 0) "${scan.failed} of ${scan.scanned} stocks couldn't be fetched" else null
        }
        return true
    }

    @Synchronized
    fun scanGolden(context: Context, quiet: Boolean = false): Boolean {
        if (goldenBusy) return false
        val app = context.applicationContext
        val store = Store.get(app)
        goldenWork = launchJob(app, _golden, "Loading NSE stock list…", quiet, "Scan failed — check your connection") { report ->
            val scan = ScanRepository(app).goldenScan { p -> report(JobState("Scanning NSE stocks…", p)) }
            if (scan.results.isNotEmpty() && Ist.isWeekday(scan.atMs) && Ist.minsOf(scan.atMs) >= GOLDEN_AFTER_MINS) {
                store.lastGoldenAutoDate = Ist.dateStr(scan.atMs)   // the background worker needn't repeat it
            }
            AlertEngine.onGolden(app, scan)
            if (scan.failed > scan.scanned / 3 && scan.scanned > 0) "${scan.failed} of ${scan.scanned} stocks couldn't be fetched" else null
        }
        return true
    }

    fun cancelIntraday() { intradayWork?.cancel() }
    fun cancelGolden() { goldenWork?.cancel() }
    fun cancelAll() { cancelIntraday(); cancelGolden() }

    private fun launchJob(
        app: Context,
        state: MutableStateFlow<JobState?>,
        firstLabel: String,
        quiet: Boolean,
        failure: String,
        block: suspend (report: (JobState) -> Unit) -> String?,
    ): Job {
        state.value = JobState(firstLabel)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val note = block { state.value = it }
                if (note != null && !quiet) _message.value = note
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!quiet) _message.value = failure
            } finally {
                state.value = null
            }
        }
        // The service watches the job flows and stops itself once both are idle.
        ScanService.start(app)
        job.start()
        return job
    }

    /** Golden-cross scans after 16:00 IST use the day's final candle. */
    const val GOLDEN_AFTER_MINS = 16 * 60

    /** The most recent weekday 16:00 IST at or before [nowMs]. */
    fun lastGoldenSlot(nowMs: Long): Long {
        val day = 86_400_000L
        val ist = nowMs + Ist.OFFSET_MS
        var t = ist - Math.floorMod(ist, day) - Ist.OFFSET_MS + GOLDEN_AFTER_MINS * 60_000L
        while (t > nowMs || !Ist.isWeekday(t)) t -= day
        return t
    }

    /** True when the saved golden-cross scan predates the latest finished session. */
    fun goldenStale(lastScanMs: Long?, nowMs: Long): Boolean =
        lastScanMs == null || lastScanMs < lastGoldenSlot(nowMs)
}
