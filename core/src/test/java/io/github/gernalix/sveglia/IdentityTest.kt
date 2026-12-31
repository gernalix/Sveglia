package io.github.gernalix.sveglia

import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class IdentityTest {
    @Test fun movedInstanceAndDelay() {
        val key = occurrenceId("test", "first", "series", "123")
        assertEquals(key, occurrenceId("test", "moved", "series", "123"))
        assertNotEquals(key, occurrenceId("test", "moved", "series", "124"))
        assertNotEquals(executionId(key, 1), executionId(key, 2))
        assertEquals(5000L, retryDelay(1))
        assertEquals(3600000L, retryDelay(42))
    }
    @Test fun allDayIsCivilTime() {
        val zone = ZoneId.of("Europe/Rome")
        assertEquals(23L, (localDay("2026-03-30", zone) - localDay("2026-03-29", zone)) / 3600000L)
        assertEquals(25L, (localDay("2026-10-26", zone) - localDay("2026-10-25", zone)) / 3600000L)
    }
}
