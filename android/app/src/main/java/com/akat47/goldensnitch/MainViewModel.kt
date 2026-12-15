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
import com.akat47.goldensnitch.work.ScanWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private val store = Store.get(app)
    private val repo = ScanRepository(app)
    private val credentials = CredentialStore.get(app)

    val settings: StateFlow<Settings> = store.settings
    val universe = store.universe
    val intraday = store.intraday
    val golden = store.golden
    val alerts = store.alerts
    val live: StateFlow<LiveStatus> = LiveHub.status
    val angelCreds: StateFlow<AngelCreds?> = credentials.creds

    private val _angelCheck = MutableStateFlow<String?>(null)
    /** Result of the last "test login", shown under the Angel One form. */
    val angelCheck: StateFlow<String?> = _angelCheck.asStateFlow()

    private val _intradayJob = MutableStateFlow<JobState?>(null)
    val intradayJob: StateFlow<JobState?> = _intradayJob.asStateFlow()

    private val _goldenJob = MutableStateFlow<JobState?>(null)
    val goldenJob: StateFlow<JobState?> = _goldenJob.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _clock = MutableStateFlow(System.currentTimeMillis())
    /** Ticks every 30 s so "market open" chips and "x min ago" labels stay current. */
    val clock: StateFlow<Long> = _clock.asStateFlow()

    private var intradayWork: Job? = null
    private var goldenWork: Job? = null
    @Volatile private var foreground = false

    init {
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
        }
    }

    fun consumeMessage() { _message.value = null }

    /** In-app auto scan: every 5 minutes while the app is on screen and the market is open. */
    private fun maybeAutoScan() {
        if (!foreground || !settings.value.autoScan) return
        if (marketNow() != Market.OPEN) return
        if (live.value.active) return                  // the live scanner rescans at every candle close
        if (intradayWork?.isActive == true || ScanRepository.isBusy) return
        val last = intraday.value?.atMs ?: 0L
        if (System.currentTimeMillis() - last < 5 * 60_000L) return
        if (store.universeForToday() == null) return   // building the universe is user-initiated in-app
        scanIntraday()
    }

    fun buildUniverse() {
        if (intradayWork?.isActive == true) return
        intradayWork = viewModelScope.launch {
            _intradayJob.value = JobState("Building today's universe…")
            try {
                val u = repo.buildUniverse { p -> _intradayJob.value = JobState("Building today's universe…", p) }
                _message.value = "${u.stocks.size} stocks qualify for intraday today"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Couldn't build the universe — check your connection"
            } finally {
                _intradayJob.value = null
            }
        }
    }

    fun scanIntraday() {
        if (intradayWork?.isActive == true) return
        if (live.value.active) {
            _message.value = "Live mode is on — it rescans at every 5-minute candle close"
            return
        }
        intradayWork = viewModelScope.launch {
            try {
                val universe = store.universeForToday() ?: run {
                    _intradayJob.value = JobState("Building today's universe…")
                    repo.buildUniverse { p -> _intradayJob.value = JobState("Building today's universe…", p) }
                }
                if (universe.stocks.isEmpty()) {
                    _message.value = "No stocks qualified today — try again later"
                    return@launch
                }
                _intradayJob.value = JobState("Scanning ${universe.stocks.size} stocks…")
                val scan = repo.intradayScan(universe) { p ->
                    _intradayJob.value = JobState("Scanning ${universe.stocks.size} stocks…", p)
                }
                AlertEngine.onIntraday(getApplication(), scan)
                if (scan.failed > scan.scanned / 3 && scan.scanned > 0) {
                    _message.value = "${scan.failed} of ${scan.scanned} stocks couldn't be fetched"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Scan failed — check your connection"
            } finally {
                _intradayJob.value = null
            }
        }
    }

    fun scanGolden() {
        if (goldenWork?.isActive == true) return
        goldenWork = viewModelScope.launch {
            _goldenJob.value = JobState("Loading NSE stock list…")
            try {
                val scan = repo.goldenScan { p -> _goldenJob.value = JobState("Scanning NSE stocks…", p) }
                AlertEngine.onGolden(getApplication(), scan)
                if (scan.failed > scan.scanned / 3 && scan.scanned > 0) {
                    _message.value = "${scan.failed} of ${scan.scanned} stocks couldn't be fetched"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Scan failed — check your connection"
            } finally {
                _goldenJob.value = null
            }
        }
    }

    fun cancelIntraday() { intradayWork?.cancel() }
    fun cancelGolden() { goldenWork?.cancel() }

    suspend fun history(ticker: String, intraday: Boolean): PriceHistory? =
        try { repo.history(ticker, intraday) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    fun updateSettings(transform: (Settings) -> Settings) {
        val before = settings.value
        store.updateSettings(transform)
        val after = settings.value
        if (before.background != after.background) ScanWorker.schedule(getApplication(), after.background)
        if (before.liveMode != after.liveMode) applyLiveMode(after.liveMode)
    }

    private fun applyLiveMode(on: Boolean) {
        val app = getApplication<Application>()
        LiveScheduler.scheduleNext(app)
        if (on) {
            LiveScheduler.clearStopped(app)
            LiveScheduler.ensureRunning(app)
            if (!LiveScheduler.inWindow()) _message.value = "Live mode will start at 09:00 on the next trading day"
        } else {
            LiveService.stop(app)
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
        LiveService.stop(getApplication())
    }

    fun sendTestAlert() = AlertEngine.sendTest(getApplication())

    fun clearAlerts() = store.clearAlerts()
}
