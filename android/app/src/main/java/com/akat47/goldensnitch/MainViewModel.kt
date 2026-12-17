package com.akat47.goldensnitch

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.akat47.goldensnitch.data.PriceHistory
import com.akat47.goldensnitch.data.Progress
import com.akat47.goldensnitch.data.ScanRepository
import com.akat47.goldensnitch.data.Settings
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.data.angel.AngelClient
import com.akat47.goldensnitch.data.angel.AngelCreds
import com.akat47.goldensnitch.data.angel.CredentialStore
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.live.LiveHub
import com.akat47.goldensnitch.live.LiveScheduler
import com.akat47.goldensnitch.live.LiveService
import com.akat47.goldensnitch.live.LiveStatus
import com.akat47.goldensnitch.notify.AlertEngine
import com.akat47.goldensnitch.paper.PaperTrader
import com.akat47.goldensnitch.paper.Quote
import com.akat47.goldensnitch.paper.Quotes
import com.akat47.goldensnitch.work.ScanJobs
import com.akat47.goldensnitch.work.ScanWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** What a running job is doing, for progress bars. */
data class JobState(val label: String, val progress: Progress? = null)

/** OPEN = new entries allowed (09:30–14:45); ENTRIES_CLOSED = 14:45–15:30, market still trading. */
enum class Market { PRE_OPEN, NO_TRADE, OPEN, ENTRIES_CLOSED, CLOSED, WEEKEND }

fun marketNow(nowMs: Long = System.currentTimeMillis()): Market {
    if (!Ist.isWeekday(nowMs)) return Market.WEEKEND
    val m = Ist.minsOf(nowMs)
    return when {
        m < Intraday.MARKET_OPEN -> Market.PRE_OPEN
        m < Intraday.NO_TRADE_END -> Market.NO_TRADE
        m <= Intraday.NEW_ENTRY_CUTOFF -> Market.OPEN
        m <= Intraday.MARKET_CLOSE -> Market.ENTRIES_CLOSED
        else -> Market.CLOSED
    }
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private companion object {
        /** Auto-build the day's universe from 08:30 (it only needs yesterday's candles). */
        const val UNIVERSE_FROM_MINS = 8 * 60 + 30
    }

    private val store = Store.get(app)
    private val repo = ScanRepository(app)
    private val credentials = CredentialStore.get(app)

    val settings: StateFlow<Settings> = store.settings
    val universe = store.universe
    val intraday = store.intraday
    val golden = store.golden
    val alerts = store.alerts
    val paper = store.paper
    val live: StateFlow<LiveStatus> = LiveHub.status
    val angelCreds: StateFlow<AngelCreds?> = credentials.creds

    private val _angelCheck = MutableStateFlow<String?>(null)
    /** Result of the last "test login", shown under the Angel One form. */
    val angelCheck: StateFlow<String?> = _angelCheck.asStateFlow()

    /** Scans run in [ScanJobs], so closing the app doesn't cancel them. */
    val intradayJob: StateFlow<JobState?> = ScanJobs.intraday
    val goldenJob: StateFlow<JobState?> = ScanJobs.golden

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _clock = MutableStateFlow(System.currentTimeMillis())
    /** Ticks every 30 s so "market open" chips and "x min ago" labels stay current. */
    val clock: StateFlow<Long> = _clock.asStateFlow()

    @Volatile private var foreground = false

    init {
        viewModelScope.launch {
            ScanJobs.message.filterNotNull().collect {
                _message.value = it
                ScanJobs.consumeMessage()
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                _clock.value = System.currentTimeMillis()
                maybeAutoScan()
            }
        }
    }

    fun onForeground(visible: Boolean) {
        foreground = visible
        if (visible) {
            _clock.value = System.currentTimeMillis()
            LiveScheduler.ensureRunning(getApplication())
            maybeAutoScan()
            if (PaperTrader.hasActive(getApplication())) PaperTrader.refreshSoon(getApplication())
        }
    }

    fun refreshPaper() {
        if (PaperTrader.hasActive(getApplication())) {
            PaperTrader.refreshSoon(getApplication(), force = true)
            _message.value = "Updating paper trades…"
        }
    }

    fun clearPaper() = PaperTrader.clear(getApplication())

    /** Shows a one-line note at the bottom of the screen. */
    fun say(text: String) { _message.value = text }

    suspend fun quote(ticker: String): Quote? = Quotes.latest(ticker)

    fun consumeMessage() { _message.value = null }

    /**
     * Keeps results fresh without a tap while the app is on screen:
     *  - before 09:30: builds today's universe if it's missing;
     *  - 09:30–14:45: scans every 5 minutes unless the market-hours scanner is on;
     *  - after 16:00 and at weekends: refreshes a golden-cross scan from an earlier session.
     */
    private fun maybeAutoScan() {
        if (!foreground) return
        val app = getApplication<Application>()
        val now = System.currentTimeMillis()
        val s = settings.value
        if (ScanJobs.busy || ScanRepository.isBusy) return
        when (marketNow(now)) {
            Market.PRE_OPEN, Market.NO_TRADE -> {
                if ((s.autoScan || s.liveMode) && !live.value.active && store.universeForToday(now) == null &&
                    Ist.minsOf(now) >= UNIVERSE_FROM_MINS
                ) ScanJobs.buildUniverse(app, quiet = true)
            }
            Market.OPEN -> {
                if (!s.autoScan || live.value.active) return   // the market-hours scanner rescans on its own
                val last = intraday.value?.atMs ?: 0L
                if (now - last >= 5 * 60_000L) ScanJobs.scanIntraday(app, quiet = true)
            }
            else -> {
                val goldenTime = !Ist.isWeekday(now) || Ist.minsOf(now) >= ScanJobs.GOLDEN_AFTER_MINS
                if (s.background && goldenTime && ScanJobs.goldenStale(golden.value?.atMs, now)) {
                    ScanJobs.scanGolden(app, quiet = true)
                }
            }
        }
    }

    fun buildUniverse() {
        ScanJobs.buildUniverse(getApplication())
    }

    fun scanIntraday() {
        val l = live.value
        // After 14:45 the scanner is only tracking paper trades: a tap runs a normal (review-only) scan.
        if (l.active && Ist.minsOf(System.currentTimeMillis()) <= Intraday.NEW_ENTRY_CUTOFF) {
            if (l.isYahoo && LiveHub.requestScan()) {
                _message.value = "Scanning now — results in about a minute"
            } else {
                _message.value = "Live mode is on — it rescans at every 5-minute candle close"
            }
            return
        }
        ScanJobs.scanIntraday(getApplication())
    }

    fun scanGolden() {
        ScanJobs.scanGolden(getApplication())
    }

    fun cancelIntraday() = ScanJobs.cancelIntraday()
    fun cancelGolden() = ScanJobs.cancelGolden()

    suspend fun history(ticker: String, intraday: Boolean): PriceHistory? =
        try { repo.history(ticker, intraday) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    fun updateSettings(transform: (Settings) -> Settings) {
        val before = settings.value
        store.updateSettings(transform)
        val after = settings.value
        if (before.background != after.background) ScanWorker.schedule(getApplication(), after.background)
        if (before.liveMode != after.liveMode || before.autoScan != after.autoScan) {
            restartScanner(turnedOn = (after.liveMode && !before.liveMode) || (after.autoScan && !before.autoScan))
        }
    }

    /** Applies a change to Auto-scan / Live mode: the running scanner restarts in the right mode, or stops. */
    private fun restartScanner(turnedOn: Boolean) {
        val app = getApplication<Application>()
        LiveScheduler.scheduleNext(app)
        if (turnedOn) LiveScheduler.clearStopped(app)
        val wasRunning = live.value.active
        if (wasRunning) LiveService.stop(app)
        viewModelScope.launch {
            if (wasRunning) delay(1_500)   // let the old service finish stopping
            LiveScheduler.ensureRunning(app)
            if (turnedOn && LiveScheduler.enabled(app) && !LiveScheduler.inWindow()) {
                _message.value = "Auto-scan starts at 09:00 on the next trading day"
            }
        }
    }

    // ── Angel One ──────────────────────────────────────────

    fun saveAngel(c: AngelCreds) {
        credentials.save(c)
        testAngel()
    }

    fun testAngel() {
        val c = credentials.load() ?: return
        viewModelScope.launch {
            _angelCheck.value = "Checking…"
            _angelCheck.value = try {
                AngelClient.login(c)
                "✓ Logged in as ${c.clientCode.trim().uppercase()}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "✗ ${e.message ?: "Login failed"}"
            }
        }
    }

    fun clearAngel() {
        credentials.clear()
        _angelCheck.value = null
        if (settings.value.liveMode) updateSettings { it.copy(liveMode = false) }
    }

    fun sendTestAlert() = AlertEngine.sendTest(getApplication())

    fun clearAlerts() = store.clearAlerts()
}
