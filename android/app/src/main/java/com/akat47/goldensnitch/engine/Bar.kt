package com.akat47.goldensnitch.engine

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneOffset

/** One OHLCV candle. [t] is the candle's start time in epoch seconds. */
data class Bar(
    val t: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
)

/** India Standard Time helpers (UTC+05:30, no DST). */
object Ist {
    const val OFFSET_MS = 19_800_000L

    private fun shifted(epochMs: Long) =
        Instant.ofEpochMilli(epochMs + OFFSET_MS).atOffset(ZoneOffset.UTC)

    /** IST calendar date, e.g. "2026-12-14". */
    fun dateStr(epochMs: Long): String = shifted(epochMs).toLocalDate().toString()

    /** Minutes since IST midnight. */
    fun minsOf(epochMs: Long): Int = shifted(epochMs).let { it.hour * 60 + it.minute }

    /** ISO day of week in IST: 1 = Monday … 7 = Sunday. */
    fun dayOfWeek(epochMs: Long): Int = shifted(epochMs).dayOfWeek.value

    /** "HH:mm" in IST. */
    fun hhmm(epochMs: Long): String = shifted(epochMs).let {
        String.format(java.util.Locale.US, "%02d:%02d", it.hour, it.minute)
    }

    fun isWeekday(epochMs: Long) = dayOfWeek(epochMs) in 1..5

    /** "17 Dec" in IST. */
    fun dayMonth(epochMs: Long): String = shifted(epochMs).let {
        "${it.dayOfMonth} " + it.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
    }

    /** [mins] past IST midnight on the IST day of [epochMs], as epoch ms. */
    fun atMins(epochMs: Long, mins: Int): Long {
        val ist = epochMs + OFFSET_MS
        return ist - Math.floorMod(ist, 86_400_000L) - OFFSET_MS + mins * 60_000L
    }
}

/** UTC calendar date of an epoch-seconds timestamp (what the web app's toISOString() gave). */
fun utcDateStr(epochSec: Long): String =
    Instant.ofEpochSecond(epochSec).atOffset(ZoneOffset.UTC).toLocalDate().toString()

/** Epoch millis of UTC midnight for "YYYY-MM-DD" (JS `new Date('YYYY-MM-DD')`). */
fun utcMidnightMs(date: String): Long =
    java.time.LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

/** Same result as JavaScript's `+x.toFixed(digits)`. */
fun roundTo(x: Double, digits: Int): Double =
    if (x.isNaN() || x.isInfinite()) x
    else BigDecimal(x).setScale(digits, RoundingMode.HALF_UP).toDouble()

fun Double.r2() = roundTo(this, 2)
fun Double.r1() = roundTo(this, 1)

/** JavaScript truthiness for a nullable number: null, 0 and NaN are falsy. */
internal fun Double?.truthy(): Boolean = this != null && this != 0.0 && !this.isNaN()
