package io.github.gernalix.sveglia

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalendarTest {
    private val info = CalendarInfo("example", "Prova", "Europe/Rome", true)
    private val raw = JSONObject(File("fixtures/event.json").readText())
    private val item = parseOccurrence(info, raw).item!!
    private val rule = Rule.parse(JSONObject(File("fixtures/rule.json").readText()))

    @Test fun parityWithCompanion() {
        val plans = planFor(item, null, null, listOf(rule, rule))
        assertEquals(2, plans.size)
        assertEquals(Instant.parse("2026-03-30T06:00:00Z").toEpochMilli(), plans[0].at)
        assertEquals("ff7183e23a42e473dbf0aa1b89c26bbc97c477bcb82d9ad36456dc1931543fcf", plans.first().runId)
        assertEquals(Instant.parse("2026-03-30T07:30:00Z").toEpochMilli(), plans[1].at)
        assertEquals(rule, Rule.parse(JSONObject(rule.json().toString())))
        val same = parseOccurrence(info, raw.put("id", "replacement")).item!!
        assertEquals(item.key, same.key)
        assertNull(parseOccurrence(info, JSONObject().put("id", "gone").put("status", "cancelled")).item)
    }
    @Test fun precedenceAndRestoration() {
        val exclusion = rule.copy(id = "exclude", priority = 21, exclude = true)
        val rules = listOf(rule, exclusion)
        assertTrue(planFor(item, null, null, rules).isEmpty())
        val series = Policy(item.masterKey!!, 1, rule.alarms)
        val single = Policy(item.key, 2, emptyList())
        assertTrue(planFor(item, single, series, rules).isEmpty())
        assertEquals(2, planFor(item, single.copy(alarms = null), series, rules).size)
        assertEquals(1, planFor(item, single.copy(alarms = listOf(rule.alarms.first())), series, rules).size)
        assertEquals(2, planFor(item, null, null, listOf(exclusion.copy(enabled = false), rule)).size)
        assertTrue(rule.copy(any = true, conditions = listOf(Condition("kind","focusTime"), Condition("allDay", "false"))).matches(item))
        assertTrue(Condition("time", "21:00-10:01").matches(item))
        assertFalse(Condition("time", "21:00-10:00").matches(item))
    }
    @Test fun schemaClosed() {
        val p = Policy(item.key, 1, rule.alarms)
        assertEquals(p, Policy.parse(JSONObject(p.forCalendar())))
        assertFails { Policy.parse(p.json().put("v", 2)) }
        assertFails { Policy.parse(p.json().put("command", "anything")) }
        assertFails { Spec.parse(Spec().json().put("v", "true")) }
        assertFails { Rule.parse(rule.json().put("enabled", 1)) }
        assertFails { Spec(devices = listOf("other")) }
        assertFails { Condition("time", "25:00-26:00") }
        assertFails { p.copy(alarms = List(12) { Spec() }).forCalendar() }
    }
    @Test fun pagedDeltaExpires() {
        val calls = mutableListOf<String>()
        val feed = CalendarFeed { _, path, _, _ ->
            calls += path
            when {
                "syncToken=" in path -> throw RemoteFailure(410)
                "pageToken=" in path -> JSONObject().put("nextSyncToken","next")
                    .put("items", JSONArray().put(JSONObject().put("id","gone").put("status","cancelled")))
                path.endsWith("test_series") -> JSONObject().put("id","test_series").put("etag","tag")
                else -> JSONObject().put("nextPageToken","page").put("items",JSONArray().put(raw))
            }
        }
        val batch = feed.download(info, "expired", item.start)
        assertTrue(batch.complete)
        assertEquals("next", batch.cursor)
        assertEquals(2, batch.changes.size)
        assertEquals(1, batch.masters.size)
        assertTrue("timeMin=" !in calls.first())
        assertTrue("timeMin=" in calls[1])
    }
    @Test fun laterPageSupersedesTombstoneAndPatchCannotCrossIdentities() {
        val tombstone = JSONObject().put("id", item.event).put("status", "cancelled")
        val feed = CalendarFeed { _, path, _, _ ->
            when {
                "pageToken=" in path -> JSONObject().put("nextSyncToken", "next").put("items", JSONArray().put(raw))
                path.endsWith("test_series") -> JSONObject().put("id", "test_series").put("etag", "series")
                else -> JSONObject().put("nextPageToken", "page").put("items", JSONArray().put(tombstone))
            }
        }
        assertEquals(item, feed.download(info, "cursor", item.start).changes.single().item)
        val old = googleObject(raw, item.key)
        val other = JSONObject(raw.toString()).put("etag", "new")
        other.getJSONObject("originalStartTime").put("dateTime", "2026-04-04T10:00:00+02:00")
        var attempted = 0
        val changed = CalendarFeed { method, _, _, _ ->
            if (method == "GET") other else { attempted++; throw RemoteFailure(412) }
        }
        val error = assertFails { changed.patch(info.id, old, Policy(item.key, 2, emptyList())) }
        assertEquals(412, (error as RemoteFailure).code)
        assertEquals(1, attempted)
    }

    @Test fun conditionalPatchPreservesOtherFields() {
        var count = 0
        val desired = Policy(item.key, 1, rule.alarms)
        val feed = CalendarFeed { method, _, body, etag ->
            count++
            if (method == "GET") raw.put("etag","updated")
            else {
                if (etag == "etag-instance-1") throw RemoteFailure(412)
                assertEquals("updated", etag)
                assertEquals(setOf("extendedProperties"), body!!.keySet())
                raw.put("extendedProperties", body.get("extendedProperties"))
            }
        }
        assertEquals(desired, feed.patch(info.id, googleObject(raw, item.key), desired).metadata())
        assertEquals(3, count)
        val conflict = CalendarFeed { method, _, _, _ ->
            if (method == "GET") raw else throw RemoteFailure(412)
        }
        assertFails { conflict.patch(info.id, GoogleObject(item.event, item.key, "old", null), desired.copy(revision = 2)) }
    }
}
