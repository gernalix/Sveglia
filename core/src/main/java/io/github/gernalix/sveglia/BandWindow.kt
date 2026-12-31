package io.github.gernalix.sveglia

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class BandTime(val hour: Int, val minute: Int)

/** L'API di Gadgetbridge non accetta una data. Si può inviare solo il prossimo HH:mm. */
fun nextBandTime(due: Long, now: Long, zone: ZoneId): BandTime? {
    val target = Instant.ofEpochMilli(due)
    val today = localTime(now, zone)
    val local = target.atZone(zone)
    val time = local.toLocalTime().truncatedTo(ChronoUnit.MINUTES)
    if (due % 60_000L != 0L || due - now < 75_000L || due - now >= DAY) return null
    if (today.toLocalTime().truncatedTo(ChronoUnit.MINUTES) == time) return null
    val date = if (time > today.toLocalTime()) today.toLocalDate() else today.toLocalDate().plusDays(1)
    val candidate = date.atTime(time)
    if (zone.rules.getValidOffsets(candidate).size != 1) return null
    if (candidate.atZone(zone).toInstant() != target) return null
    return BandTime(local.hour, local.minute)
}

// Il limite dell'editor comprende anche il prefisso. Il filtro di rimozione cerca una sottostringa.
private const val TITLE_LIMIT = 32
private fun legacyTitle(installation: String, run: String) = "SV-" + stableId("band", installation, run).take(32)
fun bandTag(installation: String, run: String) = legacyTitle(installation, run).take(TITLE_LIMIT)

/** Convalida l'intero valore persistito prima di generare la ricerca per titolo, anche per la RC 1. */
fun ownedBandTag(installation: String, run: String, stored: String): String? {
    val original = legacyTitle(installation, run)
    val current = original.take(TITLE_LIMIT)
    return current.takeIf { stored == current || stored == original }
}

data class BandCandidate(val run: String, val due: Long)
data class BandDecision(val run: String, val time: BandTime?, val issue: String?)

fun bandWindow(items: List<BandCandidate>, now: Long, zone: ZoneId, slots: Int): List<BandDecision> {
    require(slots in 0..32)
    val used = mutableSetOf<BandTime>()
    return items.sortedWith(compareBy<BandCandidate> { it.due }.thenBy { it.run }).map { item ->
        val time = nextBandTime(item.due, now, zone)
        val issue = when {
            item.due % 60_000 != 0L -> "La Band richiede un minuto intero"
            item.due - now < 75_000 -> "Tempo insufficiente per confermare il giorno"
            time == null -> "In attesa della finestra oraria sicura"
            time in used -> "Orario già coperto da un altro allarme"
            used.size >= slots -> "Nessuno slot riservato libero"
            else -> null
        }
        if (time != null && issue == null) used.add(time)
        BandDecision(item.run, time.takeIf { issue == null }, issue)
    }
}
