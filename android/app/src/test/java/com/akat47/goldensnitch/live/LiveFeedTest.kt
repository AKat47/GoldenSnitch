package com.akat47.goldensnitch.live

import com.akat47.goldensnitch.data.angel.AngelClient
import com.akat47.goldensnitch.data.angel.AngelWire
import com.akat47.goldensnitch.data.angel.Totp
import com.akat47.goldensnitch.engine.Bar
import com.akat47.goldensnitch.engine.CandleBuilder
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.OffsetDateTime

/** Angel One wire format, TOTP, candle building and scheduling — no network. */
class LiveFeedTest {

    private fun ist(s: String): Long = OffsetDateTime.parse("$s+05:30").toInstant().toEpochMilli()

    private fun quotePacket(token: String, tsMs: Long, ltpPaise: Long, dayVol: Long): ByteArray {
        val b = ByteBuffer.allocate(123).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0, 2); b.put(1, 1)
        token.toByteArray().forEachIndexed { i, c -> b.put(2 + i, c) }
        b.putLong(27, 7L); b.putLong(35, tsMs); b.putLong(43, ltpPaise)
        b.putLong(51, 10); b.putLong(59, ltpPaise); b.putLong(67, dayVol)
        b.putDouble(75, 1.0); b.putDouble(83, 2.0)
        b.putLong(91, 100_000); b.putLong(99, 101_000); b.putLong(107, 99_000); b.putLong(115, 99_500)
        return b.array()
    }

    @Test
    fun totpMatchesRfc6238() {
        val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"   // "12345678901234567890"
        assertEquals("94287082", Totp.code(secret, 59_000L, digits = 8))
        assertEquals("07081804", Totp.code(secret, 1_111_111_109_000L, digits = 8))
        assertEquals("89005924", Totp.code(secret, 1_234_567_890_000L, digits = 8))
        assertEquals("287082", Totp.code("gezd gnbv gy3t qojq gezd gnbv gy3t qojq", 59_000L))
    }

    @Test
    fun parsesQuoteAndLtpPackets() {
        val t = ist("2026-12-14T10:02:13")
        val q = AngelWire.parse(quotePacket("2885", t, 245_678, 1_234_567))
        assertNotNull(q); q!!
        assertEquals("2885", q.token)
        assertEquals(2456.78, q.ltp, 0.0)
        assertEquals(1_234_567L, q.dayVolume)
        assertEquals(t, q.exchangeTimeMs)
        assertEquals(1000.0, q.open!!, 0.0)
        assertEquals(995.0, q.prevClose!!, 0.0)

        val ltp = AngelWire.parse(quotePacket(AngelWire.NIFTY_TOKEN, t, 2_400_000, 0).copyOf(51))!!
        assertEquals(AngelWire.NIFTY_TOKEN, ltp.token)
        assertEquals(24_000.0, ltp.ltp, 0.0)
        assertNull(ltp.dayVolume)

        assertNull(AngelWire.parse(ByteArray(20)))
    }

    @Test
    fun subscribeRequest() {
        assertEquals(
            "{\"correlationID\":\"gs000001\",\"action\":1,\"params\":{\"mode\":2," +
                "\"tokenList\":[{\"exchangeType\":1,\"tokens\":[\"2885\",\"1594\"]}]}}",
            AngelWire.request(1, 2, 1, listOf("2885", "1594"), "gs-000001"),
        )
    }

    @Test
    fun buildsCandlesFromTicks() {
        val cb = CandleBuilder()
        cb.onTick(ist("2026-12-14T09:08:00"), 100.0, 5_000)    // pre-open: ignored
        cb.onTick(ist("2026-12-14T09:15:01"), 101.0, 6_000)    // includes the pre-open volume
        cb.onTick(ist("2026-12-14T09:16:30"), 103.0, 6_500)
        cb.onTick(ist("2026-12-14T09:19:59"), 100.5, 7_000)
        cb.onTick(ist("2026-12-14T09:20:00"), 102.0, 7_400)    // rolls the 09:15 candle
        val first = cb.completed().single()
        assertEquals("09:15", Ist.hhmm(first.t * 1000))
        assertEquals(listOf(101.0, 103.0, 100.5, 100.5, 7_000.0), listOf(first.open, first.high, first.low, first.close, first.volume))
        assertFalse(cb.closeIfDue(ist("2026-12-14T09:24:59")))
        assertTrue(cb.closeIfDue(ist("2026-12-14T09:25:00")))
        assertEquals(400.0, cb.completed()[1].volume, 0.0)
    }

    @Test
    fun midDayStartAndRepairDontDoubleCountVolume() {
        val cb = CandleBuilder()
        val open = ist("2026-12-14T09:15:00") / 1000
        val hist = (0 until 9).map { Bar(open + it * 300, 100.0, 101.0, 99.0, 100.0 + it, 1_000.0) }   // 09:15…09:55
        cb.seed(hist + Bar(open + 9 * 300, 1.0, 1.0, 1.0, 1.0, 1.0), ist("2026-12-14T10:01:00"))      // 10:00 still forming → dropped
        assertEquals(9, cb.completed().size)

        cb.onTick(ist("2026-12-14T10:02:00"), 110.0, 9_500)    // 9,000 already in history → 500 in the 10:00 candle
        cb.closeIfDue(ist("2026-12-14T10:05:00"))
        assertEquals(500.0, cb.completed().last().volume, 0.0)

        // After a reconnect the REST history covers 10:00 with true numbers; the live 10:05 candle is forming.
        cb.onTick(ist("2026-12-14T10:06:00"), 111.0, 9_800)
        cb.seed(hist + Bar(open + 9 * 300, 108.0, 112.0, 107.0, 110.0, 600.0), ist("2026-12-14T10:06:30"))
        cb.onTick(ist("2026-12-14T10:07:00"), 112.0, 9_900)
        cb.closeIfDue(ist("2026-12-14T10:10:00"))
        val bars = cb.completed()
        assertEquals(600.0, bars[9].volume, 0.0)
        assertEquals(112.0, bars[9].high, 0.0)
        assertEquals(300.0, bars[10].volume, 0.0)                // 9,900 − (9,000 + 600)

        cb.onTick(ist("2026-12-14T10:04:00"), 50.0, 9_950)     // late tick for a closed candle
        cb.onTick(ist("2026-12-14T15:31:00"), 120.0, 20_000)   // after the close
        assertEquals(11, cb.completed().size)
        assertFalse(cb.hasForming())
    }

    @Test
    fun completedOnlyDropsTheFormingCandle() {
        val open = ist("2026-12-14T09:15:00") / 1000
        val rows = (0 until 5).map { Bar(open + it * 300, 1.0, 1.0, 1.0, 1.0, 1.0) }   // 09:15…09:35
        assertEquals(4, Intraday.completedOnly(rows, ist("2026-12-14T09:37:00")).size)
        assertEquals(5, Intraday.completedOnly(rows, ist("2026-12-14T09:40:00")).size)
    }

    @Test
    fun parsesAngelCandles() {
        val data = JSONArray(
            """[["2026-12-12T09:15:00+05:30",2450.0,2461.5,2448.2,2460.1,152340],
                ["2026-12-12T09:20:00+05:30",2460.1,2462.0,2455.0,2456.0,98000],
                ["bad",1,2,3,4,5]]"""
        )
        val bars = AngelClient.parseCandles(data)
        assertEquals(2, bars.size)
        assertEquals(ist("2026-12-12T09:15:00") / 1000, bars[0].t)
        assertEquals(2461.5, bars[0].high, 0.0)
        assertEquals(98_000.0, bars[1].volume, 0.0)
        assertEquals("2026-12-14 09:15", AngelClient.istStamp(ist("2026-12-14T09:15:00")))
    }

    @Test
    fun schedulesNextWeekdayAtNine() {
        // Friday 16:00 IST → Monday 09:00 IST
        assertEquals(ist("2026-12-14T09:00:00"), LiveScheduler.nextStart(ist("2026-12-11T16:00:00")))
        // Monday 08:00 → same day 09:00; Monday 09:00 exactly → Tuesday
        assertEquals(ist("2026-12-14T09:00:00"), LiveScheduler.nextStart(ist("2026-12-14T08:00:00")))
        assertEquals(ist("2026-12-15T09:00:00"), LiveScheduler.nextStart(ist("2026-12-14T09:00:00")))
        assertTrue(LiveScheduler.inWindow(ist("2026-12-14T12:00:00")))
        assertFalse(LiveScheduler.inWindow(ist("2026-12-14T14:50:00")))   // after the 14:45 entry cut-off
        assertFalse(LiveScheduler.inWindow(ist("2026-12-14T15:31:00")))
        assertFalse(LiveScheduler.inWindow(ist("2026-12-13T12:00:00")))   // Sunday
        assertEquals(ist("2026-12-14T09:15:00"), LiveEngine.sessionStartMs(ist("2026-12-14T13:47:10")))
        assertEquals(ist("2026-12-14T09:15:00"), LiveEngine.sessionStartMs(ist("2026-12-14T00:10:00")))
    }
}
