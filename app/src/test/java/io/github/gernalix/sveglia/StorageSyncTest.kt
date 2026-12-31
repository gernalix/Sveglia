package io.github.gernalix.sveglia

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class StorageSyncTest {
    private lateinit var db: PhoneDb
    private val dao get() = db.store()
    @Before fun init() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), PhoneDb::class.java)
            .allowMainThreadQueries().build()
        targets.forEach { dao.save(DeviceRow(it, it)) }
        dao.save(Setting("device", "unit"))
        dao.save(Setting("endpoint", "https://example.invalid"))
    }
    @After fun close() { db.close() }

    @Test fun alertOnlyOncePerIncidentAndOnlyAfterThreshold() {
        dao.save(Setting("telegram", "1"))
        dao.save(Setting("threshold", "3"))
        dao.save(Setting("recovery", "1"))
        repeat(5) { i ->
            val due = dao.fail("uid", "Prova", "Fedora", "modifica", "RETE", 100)
            assertEquals(100L + retryDelay(i + 1), due)
            assertEquals(if (i >= 2) 1 else 0, dao.alerts().size)
        }
        dao.dropAlert("uid")
        dao.recover("uid", 999)
        assertTrue(dao.alerts().single().message.contains("sincronizzato"))
        assertTrue(dao.incidents().isEmpty())
    }

    @Test fun pendingPolicySurvivesNewPageAndDeletedEventsAreRemoved() {
        val cal = CalRow("test", "Prova", "UTC", true, true)
        dao.save(cal)
        val item = Occurrence(cal.id, "event", null, null, "Visita", "", "", "", 400000, 500000, "UTC", false)
        val policy = Policy(item.key, 2, listOf(Spec(minutes = -10)))
        dao.putPolicy(policy, "pending", "calendar")
        val change = Change(item.event, item, GoogleObject(item.event, item.key, "etag", null))
        dao.applyBatch(cal, Batch(true, "cursor", listOf(change), emptyList()), "protected", 100)
        assertEquals(policy, dao.catalog().policies[item.key])
        assertEquals(1, dao.catalog().items.size)
        dao.applyBatch(cal, Batch(false, "cursor2", listOf(Change(item.event)), emptyList()), "protected2", 150)
        assertTrue(dao.catalog().items.isEmpty())
        assertNull(dao.event(item.key))
    }

    @Test fun audioFailureThenRecoveryDoesNotInventEarlyPlayback() {
        val row = Scheduled.from(Plan("test", "Sintetico", 100, Spec(), "manual"))
        dao.save(row)
        val failed = RingItem.from(row).copy(started = 101, failure = 101, error = "AUDIO")
        repeat(2) { dao.recordAudio(row, failed) }
        assertEquals("failed", dao.past(row.run)?.outcome)
        assertNull(dao.past(row.run)?.started)
        assertEquals(listOf("failed"), dao.traces(row.run).map { it.state })
        val recovered = failed.copy(error = null, played = 2200)
        repeat(2) { dao.recordAudio(row, recovered) }
        assertEquals(2200L, dao.past(row.run)?.started)
        assertEquals(listOf("failed", "fired"), dao.traces(row.run).map { it.state })
        assertTrue(dao.halt(row.run, PHONE, 2400, 2401))
        assertEquals("AUDIO_RIPRISTINATO", dao.past(row.run)?.error)
        assertEquals(2401L, dao.past(row.run)?.stopped)
    }

    @Test fun overlappingAlarmsOpenAndStopOnlyTheChosenRun() {
        val rows = listOf("first", "second").map { id ->
            Scheduled.from(Plan(id, "Prova", 100, Spec(devices = listOf(PHONE, DESKTOP)), "manual"))
        }
        val items = rows.map { row ->
            dao.save(row)
            RingItem.from(row).copy(started = 101, played = 102).also { dao.recordAudio(row, it) }
        }
        val first = items.first()
        val second = items.last()
        assertEquals(first, items.selectedAlarm(null))
        assertEquals(second, items.selectedAlarm(runUri(second.run).lastPathSegment))
        assertEquals(first, items.nextAlarm(second.run))
        assertEquals(second, items.nextAlarm(first.run))
        assertTrue(dao.halt(second.run, PHONE, 200, 202))
        val active = dao.schedule().filter { it.state == "active" }
        assertEquals(first.run, active.single().run)
        assertEquals(first.run, active.map { RingItem.from(it) }.selectedAlarm(second.run)?.run)
        assertEquals(second.run, dao.pending().single { it.kind == "stop" }.key)
        assertNull(dao.past(first.run)?.stopped)
        assertEquals(202L, dao.past(second.run)?.stopped)
        assertNull(emptyList<RingItem>().nextAlarm(first.run))
    }

    @Test fun audioInterruptionsPreserveFirstActivationAndRecoveryTimeline() {
        val row = Scheduled.from(Plan("test", "Prova", 100, Spec(), "manual"))
        dao.save(row)
        var record = RingItem.from(row).copy(started = 101, played = 102)
        dao.recordAudio(row, record)
        for (t in listOf(300L, 500L)) {
            record = record.copy(error = "AUDIO", failure = t)
            repeat(2) { dao.recordAudio(row, record) }
            record = record.copy(error = null, played = t + 50)
            repeat(2) { dao.recordAudio(row, record) }
        }
        assertEquals(102L, dao.past(row.run)?.started)
        assertEquals("AUDIO_RIPRISTINATO", dao.past(row.run)?.error)
        assertEquals(listOf(102L, 300L, 350L, 500L, 550L), dao.traces(row.run).map { it.at })
        assertEquals(listOf("fired", "failed", "fired", "failed", "fired"), dao.traces(row.run).map { it.state })
    }

    @Test fun lockedJournalDoesNotResurrectStoppedOrCancelledAlarms() {
        val journal = DirectJournal(ApplicationProvider.getApplicationContext())
        val item = RingItem("unit", 12000, "pulse", true, 30, "Titolo sintetico")
        journal.put(item)
        assertEquals("Alarms Everywhere", journal.get("unit")?.title)
        val active = item.copy(started = 12001, played = 12002)
        assertTrue(journal.updateActive(active))
        assertTrue(journal.updateActive(active.copy(stopped = 14000)))
        assertFalse(journal.updateActive(active))
        assertEquals(14000L, journal.get("unit")?.stopped)
        journal.remove("unit")
        assertFalse(journal.updateActive(active))
        assertNull(journal.get("unit"))
    }

    @Test fun rescheduledSeriesOverridesAndSafeRetirementOfQueuedEdits() {
        val cal = CalRow("test", "Prova", "Europe/Rome", true, true)
        dao.save(cal)
        val a = Occurrence(cal.id, "first", "series", "10000000", "Visita", "", "", "",
            11_000_000, 12_000_000, cal.zone, false)
        val b = a.copy(event = "second", original = "20000000", start = 20_000_000, end = 21_000_000)
        val master = checkNotNull(a.masterKey)
        val settings = Policy(master, 1, listOf(Spec("one", minutes = -2), Spec("two", minutes = -1)))
        fun change(entry: Occurrence) = Change(entry.event, entry, GoogleObject(entry.event, entry.key, "etag", null))
        fun apply(list: List<Change>, series: Policy = settings) {
            val parent = GoogleObject("series", master, "master", series.forCalendar())
            dao.applyBatch(cal, Batch(false, "cursor", list, listOf(parent)), "cipher", 100)
        }
        apply(listOf(change(a), change(b)))
        assertEquals(4, dao.catalog().plans().size)
        dao.putPolicy(Policy(a.key, 1, emptyList()), "pending", "calendar")
        val request = JSONObject().put("calendar", cal.id).put("remote", a.event).put("series", "series").put("etag", "prior")
        dao.queue("calendar", a.key, request, 1000)
        val moved = a.copy(event = "new", start = 11_100_000)
        apply(listOf(Change(a.event), change(moved)), settings.copy(revision = 2, alarms = settings.alarms?.take(1)))
        assertEquals(1, dao.catalog().plans().size)
        assertEquals(b.key, dao.catalog().plans().single().occurrence)
        val pending = JSONObject(dao.pending().single().data)
        assertEquals("new", pending.str("remote"))
        assertEquals("prior", pending.str("etag"))
        dao.putPolicy(Policy(a.key, 2, null), "pending", "calendar")
        assertEquals(2, dao.catalog().plans().size)
        apply(listOf(change(moved.copy(original = "9999999"))))
        assertTrue(dao.pending().isEmpty())
        assertNull(dao.event(a.key))
        assertEquals(4, dao.catalog().plans().size)
        dao.applyBatch(cal, Batch(false, "cursor", listOf(Change("series")), emptyList()), "cipher", 200)
        assertTrue(dao.catalog().items.isEmpty())
        assertTrue(dao.events().isEmpty())
    }

    @Test fun crossDeviceStopIsScopedAndIdempotent() {
        val row = Scheduled.from(Plan("test","Sintetico",100, Spec(devices = targets), "manual")).copy(state = "active")
        dao.save(row)
        dao.save(Past.from(row,"fired").copy(started = 101))
        assertTrue(dao.halt(row.run, PHONE, 200, 201))
        assertTrue(dao.halt(row.run, PHONE, 202, 203))
        assertEquals(1, dao.pending().count { it.kind == "stop" })
        assertEquals(201L, dao.past(row.run)?.stopped)
        val later = row.copy(run = executionId("test", 600), due = 600, config = Spec(syncStop = false).json().toString())
        dao.save(later)
        assertFalse(dao.halt(later.run, DESKTOP, 600, 602))
        assertEquals("active", dao.schedule().single().state)
    }

    @Test fun retryIgnoresSuspendedChannelsAndConflictedHeads() {
        dao.save(Receipt("first", "manual:t", "sent", 200, 200))
        assertEquals(60201L, dao.nextRetry(300))
        dao.save(Setting("endpoint", ""))
        assertNull(dao.nextRetry(300))
        dao.save(Alert("a", "Prova", 1000, 0))
        assertNull(dao.nextRetry(300))
        dao.save(Setting("telegram", "1"))
        dao.save(Setting("alertAfter", "7300"))
        assertEquals(7300L, dao.nextRetry(300))
        dao.save(Setting("endpoint", "https://example.invalid"))
        dao.save(Pending("request", "config", "manual:t", "null", 0, 100, nextTry = 600L))
        assertEquals(600L, dao.nextRetry(300))
        dao.save(Head("manual:t", 3, "{}"))
        assertEquals(7300L, dao.nextRetry(300))
    }

    @Test fun unpairOnlyClearsRelayStateAndPreservesCalendarQueueAndHistory() {
        dao.save(Setting("paired", "https://example.invalid"))
        dao.save(Setting("cursor", "35"))
        dao.save(Head("manual:unit", 3))
        dao.save(Receipt("first", "manual:unit", "sent", 200, 200))
        dao.trace(Trace("t", "run", DESKTOP, "fired", 200))
        assertEquals("fired", dao.latestPeer("run")?.state)
        kotlin.test.assertFails { dao.clearPairing() }
        dao.save(Setting("endpoint", ""))
        dao.queue("calendar", "key", JSONObject().put("calendar", "cal"), 100)
        dao.queue("config", "manual:unit", null, 200)
        dao.clearPairing()
        assertNull(dao.latestPeer("run"))
        assertNull(dao.head("manual:unit"))
        assertTrue(dao.awaiting().isEmpty())
        assertNull(dao.option("cursor"))
        assertNull(dao.option("paired"))
        assertEquals("calendar", dao.pending().single().kind)
        assertEquals("fired", dao.traces("run").single().state)
    }

    private fun entry(id: String, kind: String, key: String, payload: JSONObject, role: String = DESKTOP) =
        JSONObject().put("id", id).put("kind", kind).put("key", key).put("data", payload).put("by", "peer")
            .put("role", role).put("rev", 2)

    @Test fun archivedHandsetCanReplayBandTelemetryButCannotClaimVibration() {
        val key = stableId("run")
        fun bandState(state: String) = entry("marker", "telemetry", key,
            JSONObject().put("state", state).put("at", 101).put("target", BAND).put("code", "SET_SENT"), PHONE)
        dao.received(bandState("unverified"), "unit", 150, mutableListOf())
        assertEquals(BAND, dao.traces(key).single().device)
        kotlin.test.assertFails { dao.received(bandState("fired"), "unit", 160, mutableListOf()) }
        assertEquals("unverified", dao.traces(key).single().state)
    }

    @Test fun peerStopBeforePhoneActivationPreservesObservedDesktopHistory() {
        val row = Scheduled.from(Plan("event", "Prova", 100, Spec(devices = listOf(PHONE, DESKTOP)), "calendar"))
        dao.save(row)
        val stopped = mutableListOf<String>()
        for ((at, state) in listOf(100 to "fired", 300 to "stopped")) {
            val payload = JSONObject().put("state", state).put("target", DESKTOP).put("at", at)
            dao.received(entry(state, "telemetry", row.run, payload), "unit", 500, stopped)
        }
        dao.received(entry("op", "stop", row.run, JSONObject().put("at", 285)), "unit", 500, stopped)
        assertEquals(listOf(row.run), stopped)
        assertEquals("stopped", dao.past(row.run)?.outcome)
        assertEquals(DESKTOP, dao.past(row.run)?.requestedBy)
        assertNull(dao.past(row.run)?.started)
        assertTrue(dao.schedule().isEmpty())
        assertEquals(listOf("received", "applied"), dao.pending().map { JSONObject(it.data).str("state") })
    }

    @Test fun staleReceiptCannotUndoFinalConfirmationAndParallelEditsConflict() {
        val key = "manual:demo"
        val incoming = ManualRow("demo", "Eventi", 120000, "manual").json(Spec("demo"))
        val local = ManualRow("demo", "Modifica", 180000, "manual").json(Spec("demo"))
        dao.queue("config", key, local, 1000)
        dao.received(entry("r", "config", key, incoming), "unit", 1001, mutableListOf())
        val conflict = JSONObject(checkNotNull(dao.head(key)?.conflict))
        assertEquals("Modifica", conflict.getJSONObject("local").str("title"))
        assertEquals("Eventi", conflict.getJSONObject("remote").str("title"))
        assertEquals("failed", JSONObject(dao.pending().last().data).str("state"))
        dao.save(Receipt("earlier", key, "sent", 200, 200))
        for (state in listOf("received", "applied", "received")) {
            val ack = JSONObject().put("state", state).put("at", 500)
            dao.received(entry("ack", "ack", "earlier", ack), "unit", 1002, mutableListOf())
        }
        assertEquals("applied", dao.receipt("earlier")?.state)
        assertTrue(dao.awaiting().isEmpty())
    }

    @Test fun configurationRevisionsAndOfflineQueue() {
        val key = "manual:demo"
        val data = ManualRow("demo", "Prova", 10000, "manual").json(Spec("demo"))
        dao.queue("config", key, data, 1)
        dao.queue("config", key, null, 2)
        assertEquals(listOf(0L, 1L), dao.pending().map { it.base })
        dao.applyConfig(key, JSONObject(dao.pending().first().data))
        assertEquals("Prova", dao.catalog().manual.getValue("demo").first.title)
        dao.applyConfig(key, null)
        assertTrue(dao.catalog().manual.isEmpty())
    }
}
