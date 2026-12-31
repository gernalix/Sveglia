package io.github.gernalix.sveglia

import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

class RemoteFailure(val code: Int, val reason: String = "HTTP $code") : Exception(reason)
fun escape(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
fun eventPath(calendar: String, event: String? = null) =
    "/calendars/" + escape(calendar) + "/events" + (event?.let { "/" + escape(it) } ?: "")
fun query(params: Map<String, String>) = params.entries.joinToString("&") { escape(it.key) + "=" + escape(it.value) }

data class CalendarInfo(val id: String, val name: String, val zone: String, val writable: Boolean)
data class GoogleObject(val id: String, val key: String, val etag: String, val raw: String?) {
    fun metadata(): Policy? = raw?.let {
        require(it.toByteArray().size <= 1024)
        Policy.parse(JSONObject(it)).takeIf { p -> p.key == key }
    }
}
data class Change(val id: String, val item: Occurrence? = null, val google: GoogleObject? = null,
                  val outsideWindow: Boolean = false)
data class Batch(val complete: Boolean, val cursor: String, val changes: List<Change>, val masters: List<GoogleObject>)

private fun instant(obj: JSONObject, fallback: String): Long {
    if (obj.has("date")) return localDay(obj.str("date"), ZoneId.of(fallback))
    val value = obj.str("dateTime")
    return try {
        OffsetDateTime.parse(value).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        LocalDateTime.parse(value).atZone(ZoneId.of(obj.optString("timeZone", fallback))).toInstant().toEpochMilli()
    }
}
fun privateValue(j: JSONObject): String? {
    val p = j.optJSONObject("extendedProperties")?.optJSONObject("private") ?: return null
    return if (p.has(PRIVATE_KEY) && !p.isNull(PRIVATE_KEY)) p.str(PRIVATE_KEY) else null
}
fun googleObject(j: JSONObject, key: String) = GoogleObject(j.str("id"), key, j.str("etag"), privateValue(j))

fun parseOccurrence(info: CalendarInfo, j: JSONObject): Change {
    val id = j.str("id")
    if (j.optString("status") == "cancelled") return Change(id)
    val start = j.getJSONObject("start")
    val original = j.optJSONObject("originalStartTime")?.let {
        if (it.has("date")) it.str("date") else instant(it, info.zone).toString()
    }
    val occurrence = Occurrence(
        info.id, id, j.optString("recurringEventId").ifEmpty { null }, original,
        j.optString("summary").ifBlank { "Senza titolo" }.take(300),
        j.optString("description").take(8192), j.optString("location").take(1000),
        j.optJSONObject("organizer")?.optString("email").orEmpty().take(320),
        instant(start, info.zone), instant(j.getJSONObject("end"), info.zone),
        start.optString("timeZone", info.zone), start.has("date"), j.optString("eventType", "default"), j.str("etag"),
    )
    return Change(id, occurrence, googleObject(j, occurrence.key))
}

/** Google espande RRULE/RDATE/EXDATE e le eccezioni. Il cursore si salva solo dopo l'ultima pagina. */
class CalendarFeed(
    private val request: (method: String, path: String, body: JSONObject?, etag: String?) -> JSONObject,
) {
    private fun get(path: String) = request("GET", path, null, null)
    private fun pages(path: String, base: Map<String, String>, add: (JSONObject) -> Unit): JSONObject {
        val params = base.toMutableMap()
        val seen = mutableSetOf<String>()
        while (true) {
            val page = get(path + "?" + query(params))
            page.optJSONArray("items")?.objects()?.forEach(add)
            val token = page.optString("nextPageToken")
            if (token.isEmpty()) return page
            require(seen.add(token))
            params["pageToken"] = token
        }
    }
    fun calendars(): List<CalendarInfo> = buildList {
        pages("/users/me/calendarList", mapOf("maxResults" to "250")) {
            if (it.optString("accessRole") != "freeBusyReader") {
                add(CalendarInfo(it.str("id"), it.optString("summaryOverride", it.optString("summary")),
                    it.optString("timeZone", "UTC"), it.optString("accessRole") in listOf("owner", "writer")))
            }
        }
    }
    fun download(info: CalendarInfo, token: String?, now: Long): Batch {
        val params = mutableMapOf("maxResults" to "2500", "showDeleted" to "true", "singleEvents" to "true")
        if (token == null) {
            params["timeMin"] = Instant.ofEpochMilli(now - 8 * DAY).toString()
            params["timeMax"] = Instant.ofEpochMilli(now + 60 * DAY).toString()
        } else params["syncToken"] = token
        val changes = mutableListOf<Change>()
        val page = try {
            pages(eventPath(info.id), params) {
                val change = parseOccurrence(info, it)
                val item = change.item
                changes += if (item != null && (item.end < now - 8 * DAY || item.start >= now + 60 * DAY)) Change(change.id, outsideWindow = true) else change
            }
        } catch (e: RemoteFailure) {
            if (e.code == 410 && token != null) return download(info, null, now)
            throw e
        }
        val latest = changes.associateBy { it.id }.values.toMutableList()
        val masters = latest.mapNotNull { it.item?.series }.distinct().mapNotNull { series ->
            try {
                val j = get(eventPath(info.id, series))
                if (j.optString("status") == "cancelled") {
                    latest += Change(series)
                    null
                } else googleObject(j, stableId("series", info.id, series))
            } catch (e: RemoteFailure) {
                if (e.code != 404 && e.code != 410) throw e
                latest += Change(series)
                null
            }
        }
        return Batch(token == null, page.str("nextSyncToken").also { require(it.isNotBlank()) }, latest, masters)
    }
    fun patch(calendar: String, previous: GoogleObject, desired: Policy): GoogleObject {
        require(previous.key == desired.key && previous.etag.isNotBlank())
        val path = eventPath(calendar, previous.id)
        val encoded = desired.forCalendar()
        val body = JSONObject().put("extendedProperties", JSONObject().put("private", JSONObject().put(PRIVATE_KEY, encoded)))
        fun update(etag: String) = googleObject(request("PATCH", path, body, etag), previous.key)
        return try {
            update(previous.etag)
        } catch (e: RemoteFailure) {
            if (e.code != 412) throw e
            val fresh = get(path)
            if (fresh.str("id") != previous.id || fresh.optString("status") == "cancelled")
                throw RemoteFailure(410, "Evento rimosso")
            if (previous.key != stableId("series", calendar, previous.id)) {
                val currentKey = parseOccurrence(CalendarInfo(calendar, "", "UTC", true), fresh).item?.key
                if (currentKey != previous.key) throw RemoteFailure(412, "Occorrenza diversa")
            }
            val current = googleObject(fresh, previous.key)
            when {
                current.raw == encoded || runCatching { current.metadata() }.getOrNull() == desired -> current
                current.raw == previous.raw -> update(current.etag)
                else -> throw RemoteFailure(412, "Conflitto Calendar")
            }
        }
    }
}
