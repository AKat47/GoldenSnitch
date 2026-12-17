package com.akat47.goldensnitch.paper

import com.akat47.goldensnitch.data.Yahoo
import com.akat47.goldensnitch.live.LiveHub
import kotlinx.coroutines.CancellationException

/** A price and where it came from. */
data class Quote(val price: Double, val atMs: Long, val live: Boolean)

object Quotes {
    /** Angel One's live tick when the live feed is streaming this stock, otherwise Yahoo's latest 1-minute close. */
    suspend fun latest(ticker: String): Quote? {
        LiveHub.livePrice(ticker)?.let { (p, ms) -> return Quote(p, ms, live = true) }
        return try {
            Yahoo.lastPrice(ticker)?.let { (p, ms) -> Quote(p, ms, live = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
