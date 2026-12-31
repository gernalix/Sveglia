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
