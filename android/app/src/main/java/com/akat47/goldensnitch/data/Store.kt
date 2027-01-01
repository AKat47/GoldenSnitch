package com.akat47.goldensnitch.data

import android.content.Context
import android.util.Log
import com.akat47.goldensnitch.engine.CrossEvent
import com.akat47.goldensnitch.engine.GoldenResult
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.IntradaySignal
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.engine.UniverseStock
import com.akat47.goldensnitch.paper.PaperTrade
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Settings(
    val alertStrong: Boolean = true,
    val alertTrigger: Boolean = true,
    val alertGolden: Boolean = true,
    /** Notify when a stock comes within ~5 sessions of a golden cross. */
    val alertNearing: Boolean = true,
    /** One push after each trading day's first scan, even when nothing qualifies. */
    val alertCheckin: Boolean = true,
    val background: Boolean = true,
    val autoScan: Boolean = true,
    /** Stream Angel One prices in market hours instead of polling Yahoo. */
    val liveMode: Boolean = false,
    /** Place a simulated order for every intraday alert. */
    val paperTrading: Boolean = true,
    /** Rupees lost if a paper trade's stop is hit; sets the quantity. */
    val paperRisk: Int = 1000,
    /** Paper trades open at the same time; 0 = no limit. */
    val paperMaxOpen: Int = 5,
    /** Rupees of stock all open paper trades may hold together; 0 = no limit. */
    val paperMaxExposure: Int = 500_000,
)

/** A signal's trade plan over the day. */
enum class PlanStatus {
    /** Today's session, scanned by 14:45: the plan can be traded. */
    ACTIVE,
    /** Scanned after the 14:45 cut-off: too late for a new trade. */
    REVIEW_ONLY,
    /** Never triggered before the 15:30 close: the plan is void. */
    EXPIRED,
    /** Triggered during the session, which has now closed: intraday trades were squared off. */
    CLOSED,
}

data class UniverseCache(val date: String, val builtAtMs: Long, val checked: Int, val stocks: List<UniverseStock>)

data class IntradayScan(
    val atMs: Long,
    val niftyChange: Double?,
    val scanned: Int,
    val failed: Int,
    val noTradeWindow: Boolean,
    val signals: List<IntradaySignal>,
    /** Where the candles came from: Yahoo (delayed) or the Angel One live feed. */
    val source: String = SOURCE_YAHOO,
) {
    val isLive: Boolean get() = source == SOURCE_ANGEL

    /** Scanned after the 14:45 cut-off: shown for review, never alerted or traded. */
    val reviewOnly: Boolean get() = !noTradeWindow && Ist.minsOf(atMs) > Intraday.NEW_ENTRY_CUTOFF

    /** 15:30 IST on the scan's day. Intraday plans never carry over; a weekend scan is closed from the start. */
    val closesAtMs: Long get() = if (Ist.isWeekday(atMs)) Ist.atMins(atMs, Intraday.MARKET_CLOSE) else atMs

    fun sessionClosed(nowMs: Long): Boolean = nowMs >= closesAtMs

    /** What [s]'s trade plan means at [nowMs]. */
    fun planStatus(s: IntradaySignal, nowMs: Long): PlanStatus = when {
        sessionClosed(nowMs) -> if (s.isTrigger) PlanStatus.CLOSED else PlanStatus.EXPIRED
        reviewOnly -> PlanStatus.REVIEW_ONLY
        else -> PlanStatus.ACTIVE
    }

    companion object {
        const val SOURCE_YAHOO = "yahoo"
        const val SOURCE_ANGEL = "angel"
    }
}

data class GoldenScan(
    val atMs: Long,
    val scanned: Int,
    val failed: Int,
    val results: List<GoldenResult>,
)

data class AlertItem(
    val atMs: Long,
    val kind: String,          // intraday | golden | test
    val ticker: String?,
    val title: String,
    val body: String,
)

/**
 * App-wide persistence: settings in SharedPreferences, scan results as JSON
 * files. Exposed as StateFlows so the UI updates when the background worker
 * finishes a scan while the app is open.
 */
class Store private constructor(private val context: Context) {

    private val prefs = context.getSharedPreferences("goldensnitch", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _universe = MutableStateFlow(readFile("universe.json") { universeFrom(it) })
    val universe: StateFlow<UniverseCache?> = _universe.asStateFlow()

    private val _intraday = MutableStateFlow(readFile("intraday.json") { intradayFrom(it) })
    val intraday: StateFlow<IntradayScan?> = _intraday.asStateFlow()

    private val _golden = MutableStateFlow(readFile("golden.json") { goldenFrom(it) })
    val golden: StateFlow<GoldenScan?> = _golden.asStateFlow()

    private val _alerts = MutableStateFlow(readFile("alerts.json") { alertsFrom(it) } ?: emptyList())
    val alerts: StateFlow<List<AlertItem>> = _alerts.asStateFlow()

    private val _paper = MutableStateFlow(readFile("paper.json") { PaperTrade.listFromJson(it) } ?: emptyList())
    /** Paper trades, newest first. */
    val paper: StateFlow<List<PaperTrade>> = _paper.asStateFlow()

    /** Read-modify-write of the paper book, atomic with respect to other callers. */
    @Synchronized
    fun updatePaper(transform: (List<PaperTrade>) -> List<PaperTrade>): List<PaperTrade> {
        val next = transform(_paper.value).sortedByDescending { it.placedMs }.take(MAX_PAPER)
        writeFile("paper.json") { PaperTrade.listToJson(next) }
        _paper.value = next
        return next
    }

    // ── Settings ───────────────────────────────────────────
    private fun readSettings() = Settings(
        alertStrong = prefs.getBoolean("alertStrong", true),
        alertTrigger = prefs.getBoolean("alertTrigger", true),
        alertGolden = prefs.getBoolean("alertGolden", true),
        alertNearing = prefs.getBoolean("alertNearing", true),
        alertCheckin = prefs.getBoolean("alertCheckin", true),
        background = prefs.getBoolean("background", true),
        autoScan = prefs.getBoolean("autoScan", true),
        paperTrading = prefs.getBoolean("paperTrading", true),
        paperRisk = prefs.getInt("paperRisk", 1000),
        paperMaxOpen = prefs.getInt("paperMaxOpen", 5),
        paperMaxExposure = prefs.getInt("paperMaxExposure", 500_000),
        liveMode = prefs.getBoolean("liveMode", false),
    )

    fun updateSettings(transform: (Settings) -> Settings) {
        val s = transform(_settings.value)
        prefs.edit()
            .putBoolean("alertStrong", s.alertStrong)
            .putBoolean("alertTrigger", s.alertTrigger)
            .putBoolean("alertGolden", s.alertGolden)
            .putBoolean("alertNearing", s.alertNearing)
            .putBoolean("alertCheckin", s.alertCheckin)
            .putBoolean("background", s.background)
            .putBoolean("autoScan", s.autoScan)
            .putBoolean("paperTrading", s.paperTrading)
            .putInt("paperRisk", s.paperRisk)
            .putInt("paperMaxOpen", s.paperMaxOpen)
            .putInt("paperMaxExposure", s.paperMaxExposure)
            .putBoolean("liveMode", s.liveMode)
            .apply()
        _settings.value = s
    }

    // ── Caches ─────────────────────────────────────────────
    /** Today's universe, or null if it was built on an earlier day. */
    fun universeForToday(nowMs: Long = System.currentTimeMillis()): UniverseCache? =
        _universe.value?.takeIf { it.date == Ist.dateStr(nowMs) && it.stocks.isNotEmpty() }

    fun saveUniverse(u: UniverseCache) {
        writeFile("universe.json") { universeJson(u) }
        _universe.value = u
    }

    fun saveIntraday(s: IntradayScan) {
        writeFile("intraday.json") { intradayJson(s) }
        _intraday.value = s
    }

    fun saveGolden(s: GoldenScan) {
        writeFile("golden.json") { goldenJson(s) }
        _golden.value = s
    }

    fun addAlerts(items: List<AlertItem>) {
        if (items.isEmpty()) return
        val all = (items + _alerts.value).take(150)
        writeFile("alerts.json") { JSONArray().apply { all.forEach { put(alertJson(it)) } } }
        _alerts.value = all
    }

    fun clearAlerts() {
        writeFile("alerts.json") { JSONArray() }
        _alerts.value = emptyList()
    }

    // ── Alert de-duplication ───────────────────────────────
    /** Keys already alerted today (reset each IST day). */
    @Synchronized
    fun claimToday(keys: Collection<String>, nowMs: Long = System.currentTimeMillis()): Set<String> {
        val today = Ist.dateStr(nowMs)
        val seen = if (prefs.getString("seenDate", null) == today)
            prefs.getStringSet("seen", emptySet())!!.toMutableSet() else mutableSetOf()
        val fresh = keys.filter { it !in seen }.toSet()
        seen += fresh
        prefs.edit().putString("seenDate", today).putStringSet("seen", seen).apply()
        return fresh
    }

    /** Keys never alerted before (kept across days, capped). */
    @Synchronized
    fun claimForever(keys: Collection<String>): Set<String> {
        val seen = prefs.getString("seenForever", "")!!.split('|').filter { it.isNotEmpty() }.toMutableList()
        val fresh = keys.filter { it !in seen }.toSet()
        seen += fresh
        prefs.edit().putString("seenForever", seen.takeLast(800).joinToString("|")).apply()
        return fresh
    }

    var lastGoldenAutoDate: String?
        get() = prefs.getString("lastGoldenAutoDate", null)
        set(v) { prefs.edit().putString("lastGoldenAutoDate", v).apply() }

    // ── File helpers ───────────────────────────────────────
    private fun <T> readFile(name: String, parse: (String) -> T): T? = runCatching {
        val f = File(context.filesDir, name)
        if (f.exists()) parse(f.readText()) else null
    }.getOrNull()

    /**
     * Saves atomically (temp file + rename). A failure here never loses the
     * in-memory result: the callers update their StateFlow either way.
     */
    @Synchronized
    private fun writeFile(name: String, json: () -> Any) {
        try {
            val text = json().toString()
            val target = File(context.filesDir, name)
            val tmp = File(context.filesDir, "$name.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w("GoldenSnitch", "Couldn't save $name", e)
        }
    }

    companion object {
        /** Paper trades kept (about a year of a few a day). */
        const val MAX_PAPER = 600

        @Volatile private var instance: Store? = null

        fun get(context: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(context.applicationContext).also { instance = it }
        }

        // ── JSON codecs ────────────────────────────────────
        private fun JSONObject.optNum(k: String): Double? = if (isNull(k) || !has(k)) null else optDouble(k)
        private fun JSONObject.optStr(k: String): String? = if (isNull(k) || !has(k)) null else optString(k)
        /** JSON has no NaN/Infinity: org.json throws on them, so they are stored as null. */
        private fun JSONObject.putNum(k: String, v: Double?) = put(k, v?.takeIf { it.isFinite() } ?: JSONObject.NULL)
        private fun JSONObject.putD(k: String, v: Double) = put(k, if (v.isFinite()) v else JSONObject.NULL)
        private fun JSONObject.num(k: String): Double = if (isNull(k)) Double.NaN else getDouble(k)

        fun universeJson(u: UniverseCache) = JSONObject().apply {
            put("date", u.date); put("builtAtMs", u.builtAtMs); put("checked", u.checked)
            put("stocks", JSONArray().apply {
                u.stocks.forEach {
                    put(JSONObject().apply {
                        put("ticker", it.ticker); put("name", it.name); putD("prevClose", it.prevClose)
                        putD("atrPct", it.atrPct); putD("atrAbs", it.atrAbs)
                        putD("avgTurnoverCr", it.avgTurnoverCr); put("avgDailyVol", it.avgDailyVol)
                    })
                }
            })
        }

        fun universeFrom(s: String): UniverseCache {
            val o = JSONObject(s)
            val arr = o.getJSONArray("stocks")
            return UniverseCache(
                o.getString("date"), o.getLong("builtAtMs"), o.optInt("checked"),
                List(arr.length()) { i ->
                    val j = arr.getJSONObject(i)
                    UniverseStock(
                        j.getString("ticker"), j.getString("name"), j.num("prevClose"),
                        j.num("atrPct"), j.num("atrAbs"), j.num("avgTurnoverCr"),
                        j.getLong("avgDailyVol"),
                    )
                },
            )
        }

        fun signalJson(s: IntradaySignal) = JSONObject().apply {
            put("ticker", s.ticker); put("name", s.name); putD("ltp", s.ltp)
            putD("changePct", s.changePct); putD("gapPct", s.gapPct); putNum("vwap", s.vwap)
            put("vwapStatus", s.vwapStatus); putNum("ema9", s.ema9); putNum("ema21", s.ema21)
            putNum("ema50", s.ema50); put("emaTrend", s.emaTrend); putNum("rsi", s.rsi)
            putNum("atr", s.atr); putD("atrPct", s.atrPct); putD("volRatio", s.volRatio)
            putD("volume", s.volume); putNum("rs", s.rs); putNum("orbHigh", s.orbHigh)
            putNum("orbLow", s.orbLow); put("orbStatus", s.orbStatus); put("score", s.score)
            put("signalType", s.signalType); put("direction", s.direction)
            put("entryState", s.entryState); put("tradeSignal", s.tradeSignal ?: JSONObject.NULL)
            put("volExceptional", s.volExceptional); putD("entry", s.entry); putD("sl", s.sl)
            putD("t1", s.t1); putD("t2", s.t2); putD("rr", s.rr); put("candles", s.candles)
            putNum("dayChangePct", s.dayChangePct)
        }

        fun signalFrom(j: JSONObject) = IntradaySignal(
            ticker = j.getString("ticker"), name = j.getString("name"), ltp = j.num("ltp"),
            changePct = j.num("changePct"), gapPct = j.num("gapPct"), vwap = j.optNum("vwap"),
            vwapStatus = j.getString("vwapStatus"), ema9 = j.optNum("ema9"), ema21 = j.optNum("ema21"),
            ema50 = j.optNum("ema50"), emaTrend = j.getString("emaTrend"), rsi = j.optNum("rsi"),
            atr = j.optNum("atr"), atrPct = j.num("atrPct"), volRatio = j.num("volRatio"),
            volume = j.num("volume"), rs = j.optNum("rs"), orbHigh = j.optNum("orbHigh"),
            orbLow = j.optNum("orbLow"), orbStatus = j.getString("orbStatus"), score = j.getInt("score"),
            signalType = j.getString("signalType"), direction = j.getString("direction"),
            entryState = j.getString("entryState"), tradeSignal = j.optStr("tradeSignal"),
            volExceptional = j.getBoolean("volExceptional"), entry = j.num("entry"),
            sl = j.num("sl"), t1 = j.num("t1"), t2 = j.num("t2"),
            rr = j.num("rr"), candles = j.getInt("candles"),
            dayChangePct = j.optNum("dayChangePct"),
        )

        fun intradayJson(s: IntradayScan) = JSONObject().apply {
            put("atMs", s.atMs); putNum("niftyChange", s.niftyChange); put("scanned", s.scanned)
            put("failed", s.failed); put("noTradeWindow", s.noTradeWindow); put("source", s.source)
            put("signals", JSONArray().apply { s.signals.forEach { put(signalJson(it)) } })
        }

        fun intradayFrom(str: String): IntradayScan {
            val o = JSONObject(str)
            val arr = o.getJSONArray("signals")
            return IntradayScan(
                o.getLong("atMs"), o.optNum("niftyChange"), o.optInt("scanned"), o.optInt("failed"),
                o.optBoolean("noTradeWindow"), List(arr.length()) { signalFrom(arr.getJSONObject(it)) },
                o.optString("source", IntradayScan.SOURCE_YAHOO),
            )
        }

        fun goldenJson(s: GoldenScan) = JSONObject().apply {
            put("atMs", s.atMs); put("scanned", s.scanned); put("failed", s.failed)
            put("results", JSONArray().apply {
                s.results.forEach { r ->
                    put(JSONObject().apply {
                        put("t", r.ticker); put("n", r.name); put("g", r.isGolden)
                        putD("s50", r.sma50); putD("s200", r.sma200); putD("sp", r.spreadPct)
                        r.lastCross?.let { put("cd", it.date); put("cg", it.golden); putD("cp", it.price) }
                        putNum("ds", r.daysSince?.toDouble()); putNum("ps", r.pctSince)
                        putD("ltp", r.ltp); put("asOf", r.asOf)
                        putNum("s10", r.spread10); putNum("sl50", r.slope50); putNum("sl200", r.slope200)
                        putNum("to", r.turnoverCr); putNum("cx", r.crossIn?.toDouble())
                    })
                }
            })
        }

        fun goldenFrom(str: String): GoldenScan {
            val o = JSONObject(str)
            val arr = o.getJSONArray("results")
            return GoldenScan(
                o.getLong("atMs"), o.optInt("scanned"), o.optInt("failed"),
                List(arr.length()) { i ->
                    val j = arr.getJSONObject(i)
                    GoldenResult(
                        ticker = j.getString("t"), name = j.getString("n"), isGolden = j.getBoolean("g"),
                        sma50 = j.num("s50"), sma200 = j.num("s200"), spreadPct = j.num("sp"),
                        lastCross = if (j.has("cd")) CrossEvent(j.getString("cd"), j.getBoolean("cg"), j.num("cp")) else null,
                        daysSince = j.optNum("ds")?.toInt(), pctSince = j.optNum("ps"),
                        ltp = j.num("ltp"), asOf = j.optString("asOf"),
                        spread10 = j.optNum("s10"), slope50 = j.optNum("sl50"), slope200 = j.optNum("sl200"),
                        turnoverCr = j.optNum("to"), crossIn = j.optNum("cx")?.toInt(),
                    )
                },
            )
        }

        fun alertJson(a: AlertItem) = JSONObject().apply {
            put("atMs", a.atMs); put("kind", a.kind); put("ticker", a.ticker ?: JSONObject.NULL)
            put("title", a.title); put("body", a.body)
        }

        fun alertsFrom(str: String): List<AlertItem> {
            val arr = JSONArray(str)
            return List(arr.length()) { i ->
                val j = arr.getJSONObject(i)
                AlertItem(j.getLong("atMs"), j.getString("kind"), j.optStr("ticker"), j.getString("title"), j.getString("body"))
            }
        }
    }
}
