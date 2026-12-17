package com.akat47.goldensnitch.work

import com.akat47.goldensnitch.live.LiveHub
import com.akat47.goldensnitch.live.LiveStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/** When the app refreshes scans on its own — no network. */
class AutoScanScheduleTest {

    private fun ist(s: String): Long = OffsetDateTime.parse("$s+05:30").toInstant().toEpochMilli()

    @Test
    fun goldenSlotIsTheLatestWeekday4pm() {
        // Thu 17 Dec 2026
        assertEquals(ist("2026-12-16T16:00:00"), ScanJobs.lastGoldenSlot(ist("2026-12-17T10:00:00")))
        assertEquals(ist("2026-12-17T16:00:00"), ScanJobs.lastGoldenSlot(ist("2026-12-17T16:30:00")))
        assertEquals(ist("2026-12-17T16:00:00"), ScanJobs.lastGoldenSlot(ist("2026-12-17T16:00:00")))
        // Weekend and Monday morning fall back to Friday
        assertEquals(ist("2026-12-18T16:00:00"), ScanJobs.lastGoldenSlot(ist("2026-12-20T11:00:00")))
        assertEquals(ist("2026-12-18T16:00:00"), ScanJobs.lastGoldenSlot(ist("2026-12-21T09:00:00")))
    }

    @Test
    fun goldenIsStaleOnlyAfterANewSessionCloses() {
        val wedEvening = ist("2026-12-16T17:10:00")
        assertTrue(ScanJobs.goldenStale(null, ist("2026-12-17T10:00:00")))
        assertFalse(ScanJobs.goldenStale(wedEvening, ist("2026-12-17T10:00:00")))
        assertFalse(ScanJobs.goldenStale(wedEvening, ist("2026-12-17T15:59:00")))
        assertTrue(ScanJobs.goldenStale(wedEvening, ist("2026-12-17T16:05:00")))
        assertTrue(ScanJobs.goldenStale(ist("2026-12-16T15:00:00"), ist("2026-12-16T16:30:00")))
    }

    @Test
    fun scanRequestsAreConflated() = runBlocking {
        LiveHub.drainRequests()
        assertTrue(LiveHub.requestScan())
        assertTrue(LiveHub.requestScan())
        assertTrue(LiveHub.awaitRequest(100))
        assertFalse(LiveHub.awaitRequest(100))
        assertFalse(LiveHub.awaitRequest(0))
    }

    @Test
    fun liveStatusKnowsItsSource() {
        assertTrue(LiveStatus(source = LiveStatus.SOURCE_YAHOO).isYahoo)
        assertFalse(LiveStatus().isYahoo)
    }
}
