package com.akat47.goldensnitch.paper

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

enum class PaperState { PENDING, OPEN, CLOSED, EXPIRED }

/**
 * One simulated intraday order, placed when an alert reached the phone.
 * The plan fields are fixed when it's placed; everything after [state] is
 * recomputed by [PaperSim.replay] from the day's 5-minute candles.
 */
data class PaperTrade(
    val id: String,                 // "$date:$ticker" — one paper trade per stock per day
    val date: String,               // IST yyyy-MM-dd
    val ticker: String,
    val name: String,
    val bull: Boolean,
    val qty: Int,
    val placedMs: Long,             // when the alert's scan ran
    val market: Boolean,            // BUY/SELL NOW alert: filled at [placedPrice] straight away
    val placedPrice: Double,        // last price when placed
    val entry: Double,              // stop-entry level from the plan
    val sl: Double,
    val t1: Double,
    val t2: Double,
    val score: Int,
    val state: PaperState = PaperState.PENDING,
    val fillMs: Long? = null,
    val fillPrice: Double? = null,
    val t1Ms: Long? = null,         // half booked at T1, stop moved to the fill price
    val t1Price: Double? = null,
    val exitMs: Long? = null,       // the rest (or all) closed / order expired
    val exitPrice: Double? = null,
    val exitReason: String? = null, // STOP, BREAKEVEN, T2, SQUARE_OFF, EXPIRED, SKIPPED, MAX_OPEN, MAX_EXPOSURE
    val lastPrice: Double? = null,  // latest candle close, for open P&L
    val lastMs: Long? = null,
    /** The alert's signal as JSON (score factors, levels, NIFTY change) when it was placed; for analysis. */
    val signal: String? = null,
    /** [placedPrice] is an Angel One live tick taken when the alert fired (a real fill price). */
    val liveFill: Boolean = false,
    /** Version of the settlement rules last applied ([PaperSim.VERSION]). */
    val sim: Int = 1,
    /** Entry rules the order was placed under ([PaperSim.RULES]); older trades keep the rules they had. */
    val rules: Int = 1,
    /** Shares sized from the plan. [qty] can be lower once the order fills (see [PaperSim.fill]). */
    val planQty: Int = qty,
    /** Shares the risk setting asked for, before the total-exposure cap; above [planQty] when the cap shrank the order. */
    val sizedQty: Int = planQty,
    /** Stock value this order may use, reserved from the total-exposure cap; null = placed with no cap. */
    val maxValue: Double? = null,
) {
    val side: String get() = if (bull) "BUY" else "SELL"
    val active: Boolean get() = state == PaperState.PENDING || state == PaperState.OPEN
    val filled: Boolean get() = fillPrice != null

    /** Shares booked at T1 (half, rounded down) and the rest. */
    val firstLot: Int get() = qty / 2
    val secondLot: Int get() = qty - firstLot
    val openQty: Int get() = when (state) {
        PaperState.OPEN -> if (t1Price != null) secondLot else qty
        else -> 0
    }

    /** Stock value held, or reserved by an order that hasn't filled yet. Halves once T1 is booked. */
    val exposure: Double get() = when (state) {
        PaperState.OPEN -> openQty * (fillPrice ?: entry)
        PaperState.PENDING -> maxValue ?: (planQty * max(entry, placedPrice))
        else -> 0.0
    }

    /** Rupees lost if the stop is hit after a fill at the planned entry — what sizing aimed for. */
    val plannedRisk: Double get() = planQty * abs(entry - sl)

    private fun move(from: Double, to: Double) = if (bull) to - from else from - to

    /** Booked + open P&L before charges. */
    val grossPnl: Double get() {
        val fill = fillPrice ?: return 0.0
        var pnl = 0.0
        if (t1Price != null && firstLot > 0) pnl += firstLot * move(fill, t1Price)
        val restQty = if (t1Price != null) secondLot else qty
        val mark = exitPrice ?: lastPrice
        if (mark != null) pnl += restQty * move(fill, mark)
        return pnl
    }

    /** Approximate Angel One intraday charges for the orders executed (and to come, if open). */
    val charges: Double get() {
        val fill = fillPrice ?: return 0.0
        val orders = mutableListOf(qty * fill to bull)               // value, isBuy
        if (t1Price != null && firstLot > 0) orders += firstLot * t1Price to !bull
        val restQty = if (t1Price != null) secondLot else qty
        val mark = exitPrice ?: lastPrice ?: fill
        orders += restQty * mark to !bull
        return Charges.intraday(orders)
    }

    val netPnl: Double get() = grossPnl - charges

    /** Net result in units of the planned risk. */
    val rMultiple: Double? get() = if (filled && plannedRisk > 0) netPnl / plannedRisk else null

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("date", date); put("ticker", ticker); put("name", name); put("bull", bull)
        put("qty", qty); put("placedMs", placedMs); put("market", market)
        putD("placedPrice", placedPrice); putD("entry", entry); putD("sl", sl); putD("t1", t1); putD("t2", t2)
        put("score", score); put("state", state.name)
        put("fillMs", fillMs ?: JSONObject.NULL); putN("fillPrice", fillPrice)
        put("t1Ms", t1Ms ?: JSONObject.NULL); putN("t1Price", t1Price)
        put("exitMs", exitMs ?: JSONObject.NULL); putN("exitPrice", exitPrice)
        put("exitReason", exitReason ?: JSONObject.NULL)
        putN("lastPrice", lastPrice); put("lastMs", lastMs ?: JSONObject.NULL)
        put("signal", signal ?: JSONObject.NULL)
        put("liveFill", liveFill); put("sim", sim)
        put("rules", rules); put("planQty", planQty)
        put("sizedQty", sizedQty); putN("maxValue", maxValue)
    }

    companion object {
        /** Each trade is capped at this much stock value. */
        const val MAX_POSITION_VALUE = 200_000.0

        /** Shares so a stop-loss costs about [risk] rupees, capped at [MAX_POSITION_VALUE]. */
        fun sizeFor(entry: Double, sl: Double, risk: Double): Int {
            val perShare = abs(entry - sl)
            if (!(entry > 0) || !(perShare > 0)) return 0
            val byRisk = floor(risk / perShare)
            val byValue = floor(MAX_POSITION_VALUE / entry)
            return max(1.0, min(byRisk, byValue)).toInt()
        }

        /**
         * Fits an order of [qty] shares at [price] into [room] rupees of unused
         * exposure: the full order if it fits, fewer shares if at least half of
         * it does, else 0 (skip it: flat brokerage eats a small position's profit).
         */
        fun fitToRoom(qty: Int, price: Double, room: Double): Int {
            if (qty <= 0 || !(price > 0) || !(room > 0)) return 0
            val fits = floor(room / price + 1e-6).coerceAtMost(qty.toDouble()).toInt()
            return if (fits > 0 && fits * 2L >= qty) fits else 0
        }

        private fun JSONObject.putD(k: String, v: Double) = put(k, if (v.isFinite()) v else 0.0)
        private fun JSONObject.putN(k: String, v: Double?) = put(k, v?.takeIf { it.isFinite() } ?: JSONObject.NULL)
        private fun JSONObject.optD(k: String): Double? = if (isNull(k)) null else optDouble(k).takeIf { !it.isNaN() }
        private fun JSONObject.optL(k: String): Long? = if (isNull(k)) null else optLong(k)

        fun fromJson(j: JSONObject) = PaperTrade(
            id = j.getString("id"), date = j.getString("date"), ticker = j.getString("ticker"),
            name = j.optString("name", j.getString("ticker")), bull = j.getBoolean("bull"), qty = j.getInt("qty"),
            placedMs = j.getLong("placedMs"), market = j.optBoolean("market"),
            placedPrice = j.getDouble("placedPrice"), entry = j.getDouble("entry"), sl = j.getDouble("sl"),
            t1 = j.getDouble("t1"), t2 = j.getDouble("t2"), score = j.optInt("score"),
            state = runCatching { PaperState.valueOf(j.getString("state")) }.getOrDefault(PaperState.PENDING),
            fillMs = j.optL("fillMs"), fillPrice = j.optD("fillPrice"),
            t1Ms = j.optL("t1Ms"), t1Price = j.optD("t1Price"),
            exitMs = j.optL("exitMs"), exitPrice = j.optD("exitPrice"),
            exitReason = if (j.isNull("exitReason")) null else j.optString("exitReason"),
            lastPrice = j.optD("lastPrice"), lastMs = j.optL("lastMs"),
            signal = if (!j.has("signal") || j.isNull("signal")) null else j.optString("signal"),
            liveFill = j.optBoolean("liveFill", false),
            sim = j.optInt("sim", 1),
            rules = j.optInt("rules", 1),
            planQty = j.optInt("planQty", j.getInt("qty")),
            sizedQty = j.optInt("sizedQty", j.optInt("planQty", j.getInt("qty"))),
            maxValue = if (j.has("maxValue")) j.optD("maxValue") else null,
        )

        fun listToJson(list: List<PaperTrade>): JSONArray = JSONArray().apply { list.forEach { put(it.toJson()) } }

        fun listFromJson(text: String): List<PaperTrade> {
            val a = JSONArray(text)
            return (0 until a.length()).mapNotNull { runCatching { fromJson(a.getJSONObject(it)) }.getOrNull() }
        }
    }
}

/** Angel One equity-intraday charges (approximate; non-brokerage rates are the exchange's and government's). */
object Charges {
    /** [orders]: executed value and whether it was a buy. */
    fun intraday(orders: List<Pair<Double, Boolean>>): Double {
        var brokerage = 0.0
        var turnover = 0.0
        var sells = 0.0
        var buys = 0.0
        for ((value, isBuy) in orders) {
            if (value <= 0) continue
            brokerage += (value * 0.001).coerceAtMost(20.0).coerceAtLeast(5.0)   // lower of ₹20 or 0.1%, min ₹5
            turnover += value
            if (isBuy) buys += value else sells += value
        }
        val stt = sells * 0.00025            // 0.025% on the sell side
        val exchange = turnover * 0.0000325  // NSE transaction charges ≈ 0.00325%
        val sebi = turnover * 0.000001       // ₹10 per crore
        val stamp = buys * 0.00003           // 0.003% on the buy side
        val gst = (brokerage + exchange + sebi) * 0.18
        return brokerage + stt + exchange + sebi + stamp + gst
    }
}
