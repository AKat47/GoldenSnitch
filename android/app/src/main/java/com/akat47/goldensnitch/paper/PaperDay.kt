package com.akat47.goldensnitch.paper

/** One day of paper trading, summed up for the Paper tab. */
data class PaperDay(
    val won: Int,
    val lost: Int,
    val open: Int,
    val waiting: Int,
    val cancelled: Int,
    /** Money put in across every fill of the day (quantity × fill price). */
    val invested: Double,
    /** What the still-open shares are worth at the latest price. */
    val inMarket: Double,
    /** Net P&L of trades already closed. */
    val closedPnl: Double,
    /** Net P&L of open trades at the latest price (including any T1 already booked). */
    val openPnl: Double,
) {
    val closed: Int get() = won + lost
    val total: Int get() = won + lost + open + waiting + cancelled
    val filled: Int get() = won + lost + open
    val net: Double get() = closedPnl + openPnl

    companion object {
        fun of(trades: List<PaperTrade>, date: String): PaperDay {
            val day = trades.filter { it.date == date }
            val closed = day.filter { it.state == PaperState.CLOSED }
            val open = day.filter { it.state == PaperState.OPEN }
            return PaperDay(
                won = closed.count { it.netPnl > 0 },
                lost = closed.count { it.netPnl <= 0 },
                open = open.size,
                waiting = day.count { it.state == PaperState.PENDING },
                cancelled = day.count { it.state == PaperState.EXPIRED },
                invested = day.sumOf { t -> t.fillPrice?.let { t.qty * it } ?: 0.0 },
                inMarket = open.sumOf { t -> t.openQty * (t.lastPrice ?: t.fillPrice ?: 0.0) },
                closedPnl = closed.sumOf { it.netPnl },
                openPnl = open.sumOf { it.netPnl },
            )
        }
    }
}
