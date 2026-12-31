package io.github.gernalix.sveglia

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.math.min

fun stableId(vararg parts: String): String {
    require(parts.none { '\u001f' in it })
    val bytes = parts.joinToString("\u001f").toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }
}

fun freshId() = UUID.randomUUID().toString()
fun occurrenceId(calendar: String, event: String, series: String?, original: String?): String =
    if (series == null) stableId("once", calendar, event)
    else stableId("instance", calendar, series, requireNotNull(original))

fun executionId(alarm: String, at: Long) = stableId("run", alarm, at.toString())
fun localDay(date: String, zone: ZoneId): Long = LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli()
fun localTime(at: Long, zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(at).atZone(zone)
fun retryDelay(attempt: Int, initial: Int = 5): Long =
    min(3_600_000L, initial.coerceIn(1, 600) * 1000L * (1L shl (attempt - 1).coerceIn(0, 12)))
