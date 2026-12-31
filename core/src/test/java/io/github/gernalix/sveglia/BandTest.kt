package io.github.gernalix.sveglia

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class BandTest {
    private val zone = ZoneId.of("Europe/Rome")
    private fun epoch(s: String) = Instant.parse(s).toEpochMilli()
    @Test fun neverWrongDayOrAmbiguousMinute() {
        val n = epoch("2026-03-28T17:00:00Z")
        assertNull(nextBandTime(n + 25 * 3600000, n, zone))
        assertNull(nextBandTime(n + 30_000, n, zone))
        assertNull(nextBandTime(n + 600_001, n, zone))
        assertEquals(BandTime(7, 0), nextBandTime(epoch("2026-03-29T05:00:00Z"), n, zone))
        for (h in listOf("00", "01")) {
            assertNull(nextBandTime(epoch("2026-10-25T" + h + ":30:00Z"), epoch("2026-10-24T20:00:00Z"), zone))
        }
    }
    @Test fun titlesFitTheEditorAndOnlyExactOwnedRowsCanBeRetired() {
        val old = "SV-" + stableId("band", "unit", "demo").take(32)
        val current = bandTag("unit", "demo")
        assertEquals(32, current.length)
        assertEquals(old.take(32), current)
        for (stored in listOf(current, old)) {
            assertEquals(current, ownedBandTag("unit", "demo", stored))
            assertNull(ownedBandTag("other", "demo", stored))
            assertNull(ownedBandTag("unit", "different", stored))
        }
        for (foreign in listOf("SV-", current.dropLast(1), old.dropLast(1), current + "xyz", old + "x")) {
            assertNull(ownedBandTag("unit", "demo", foreign))
        }
    }

    @Test fun reservedSlotsOnly() {
        val n = epoch("2026-03-28T17:00:00Z")
        val results = bandWindow(listOf(BandCandidate("a", n+600000), BandCandidate("b", n+600000),
            BandCandidate("c", n+1200000)), n, zone, 1)
        assertEquals(1, results.count { it.time != null })
        assertEquals("a", results.first().run)
        assertNotEquals(bandTag("unit","a"), bandTag("unit","b"))
        assertNotEquals(bandTag("unit","a"), bandTag("unit2","a"))
    }
}
