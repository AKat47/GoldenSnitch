package com.akat47.goldensnitch

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

/** Number formatting shared by the UI and notifications (Indian digit grouping). */
object Fmt {
    private val india = Locale("en", "IN")

    private fun fmt(x: Double, digits: Int): String =
        NumberFormat.getNumberInstance(india).apply {
            minimumFractionDigits = digits
            maximumFractionDigits = digits
        }.format(x)

    fun price(x: Double): String = "₹" + fmt(x, 2)

    fun priceShort(x: Double): String = "₹" + fmt(x, if (abs(x) >= 1000) 0 else 2)

    fun num(x: Double, digits: Int = 2): String = fmt(x, digits)

    /** Whole rupees, "₹1,240". */
    fun inr(x: Double): String = "₹" + fmt(x, 0)

    fun pct(x: Double, digits: Int = 2): String = (if (x > 0) "+" else "") + fmt(x, digits) + "%"

    fun ratio(x: Double): String = fmt(x, 1) + "×"

    /** "as of 17 Dec 11:42" (IST): when a score was computed. */
    fun asOf(epochMs: Long): String = "as of ${com.akat47.goldensnitch.engine.Ist.dayMonth(epochMs)} ${com.akat47.goldensnitch.engine.Ist.hhmm(epochMs)}"

    fun compact(x: Double): String = when {
        x >= 1e7 -> fmt(x / 1e7, 1) + " Cr"
        x >= 1e5 -> fmt(x / 1e5, 1) + " L"
        x >= 1e3 -> fmt(x / 1e3, 1) + "K"
        else -> fmt(x, 0)
    }
}
