package xyz.plcliangpicup.phigrosscore.ui

import org.junit.Assert.*
import org.junit.Test
import xyz.plcliangpicup.phigrosscore.data.*

class OverviewCoverTest {
    @Test fun sessionOwnerIsReusedOnlyForTheSameEncryptedValue() {
        val cache = SessionCacheOwner()
        assertEquals("first", cache.resolve("a") { "first" })
        assertEquals("first", cache.resolve("a") { error("duplicate decode") })
        assertNull(cache.resolve("b") { null })
        assertEquals("second", cache.resolve("b") { "second" })
        assertNull(cache.resolve(null) { error("signed out") })
        assertEquals("third", cache.resolve("b") { "third" })
    }

    @Test fun deltaUsesOneSignedNumber() {
        assertEquals("+0.0069", overviewDelta(0.0068999999))
        assertEquals("-0.0120", overviewDelta(-0.012))
        listOf(null, 0.0, -.00001, Double.NaN).forEach { assertNull(overviewDelta(it)) }
    }

    @Test fun onlyVerifiedPendingCheckinIsHighlighted() {
        val status = CheckinStatus("2026-12-13", "2026-12", 0, 4)
        val pending = AppUiState(hasStoredSessionToken = true, checkin = status)
        assertTrue(checkinPending(pending))
        assertFalse(checkinPending(pending.copy(hasStoredSessionToken = false)))
        assertFalse(checkinPending(pending.copy(checkin = null)))
        assertFalse(checkinPending(pending.copy(checkinError = "offline")))
        assertFalse(checkinPending(pending.copy(checkin = status.copy(today = CheckinRecord(status.serverDate, 15, 88, 1)))))
    }
}
