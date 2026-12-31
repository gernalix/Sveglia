package io.github.gernalix.sveglia

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class BandPickerTest {
    @Test fun onlyKnownBandsWithValidAddressesAreShownOnce() {
        val candidate = KnownBand("Smart Band", List(6) { "A" + it }.joinToString(":"), false)
        val connected = candidate.copy(connected = true)
        val devices = listOf(candidate, connected, candidate.copy(name = "Altro"),
            candidate.copy(address = "02" + ":00".repeat(5)), candidate.copy(address = "n/a"))
        val choice = bandChoices(devices).single()
        assertEquals(connected, choice)
        assertFalse(choice.label.contains(choice.address))
    }
}
