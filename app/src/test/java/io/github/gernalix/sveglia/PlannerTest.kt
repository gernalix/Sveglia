package io.github.gernalix.sveglia

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class PlannerTest {
    private lateinit var db: PhoneDb
    private val dao get() = db.store()
    private val scheduled = mutableListOf<String>()
    private val removed = mutableListOf<String>()
    private val tags = mutableListOf<String>()
    private val dismissed = mutableListOf<String>()
    private val clock = object : ClockDriver {
        override fun available() = true
        override fun schedule(row: Scheduled) { scheduled += row.run }
        override fun cancel(run: String) { removed += run }
    }
    private val band = object : BandDriver {
        override fun available(app: String) = true
        override fun set(row: BandRow, time: BandTime) { tags += row.tag }
        override fun dismiss(row: BandRow) { dismissed += row.tag }
    }
    @Before fun init() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), PhoneDb::class.java)
            .allowMainThreadQueries().build()
        targets.forEach { dao.save(DeviceRow(it, it)) }
        dao.save(Setting("installation", "unit"))
        dao.save(Setting("bandEnabled", "1"))
        dao.save(Setting("bandAddress", List(6) { "00" }.joinToString(":")))
        dao.save(Setting("slots", "1"))
    }
    @After fun close() { db.close() }

    @Test fun rescheduleAndReconnectByTitle() {
        val spec = Spec("unit", devices = targets)
        dao.save(ManualRow("unit", "Esempio", 1200000, "manual"))
        dao.replaceSpecs("manual:unit", listOf(spec))
        repeat(2) { dao.reconcile(clock, band, 120000) }
        assertEquals(1, scheduled.size)
        assertEquals(1, tags.size)
        assertEquals("unverified", dao.programming(scheduled.first(), BAND)?.state)
        dao.reconcile(clock, band, 210000, reconnect = true)
        assertEquals(listOf(tags.first()), dismissed)
        assertEquals(tags.first(), tags.last())
        dao.save(ManualRow("unit", "Esempio", 1500000, "manual"))
        dao.reconcile(clock, band, 220000)
        assertEquals(2, scheduled.size)
        assertEquals(scheduled.first(), removed.single())
        assertEquals(3, tags.size)
        dao.removeManual("unit")
        dao.reconcile(clock, band, 240000)
        assertEquals(tags, dismissed)
        assertTrue(dao.schedule().isEmpty())
    }

    @Test fun preUpgradeAlarmAndPendingRemovalUseTheSameEditorSafeTitle() {
        val row = ManualRow("band", "Prova", 1200000, "manual")
        dao.save(row)
        dao.replaceSpecs("manual:band", listOf(Spec("band", devices = listOf(BAND))))
        dao.reconcile(clock, band, 120000)
        val current = dao.band().single()
        val previous = "SV-" + stableId("band", "unit", current.run).take(32)
        dao.save(current.copy(tag = previous))
        dao.save(row.copy(enabled = false))
        dao.reconcile(clock, band, 130000)
        assertEquals(previous, dao.removals().single().tag)
        dao.reconcile(clock, band, 140000, reconnect = true)
        assertEquals(listOf(current.tag, current.tag), dismissed)
    }

    @Test fun pauseResumeAndRetryOwnRemovalOnlyUntilDue() {
        val row = ManualRow("band", "Prova", 1200000, "manual")
        dao.save(row)
        dao.replaceSpecs("manual:band", listOf(Spec("band", devices = listOf(BAND))))
        dao.reconcile(clock, band, 120000)
        val owned = tags.single()
        dao.save(row.copy(enabled = false))
        dao.reconcile(clock, band, 130000)
        assertTrue(dao.schedule().isEmpty())
        assertEquals(owned, dao.removals().single().tag)
        dao.reconcile(clock, band, 140000, reconnect = true)
        assertEquals(listOf(owned, owned), dismissed)
        dao.save(row)
        dao.reconcile(clock, band, 150000)
        assertTrue(dao.removals().isEmpty())
        dao.reconcile(clock, band, 160000, reconnect = true)
        assertEquals(2, dismissed.size)
        dao.removeManual(row.id)
        dao.reconcile(clock, band, 180000)
        assertEquals(3, dismissed.size)
        dao.reconcile(clock, band, row.due, reconnect = true)
        assertTrue(dao.removals().isEmpty())
        assertEquals(3, dismissed.size)
    }

    @Test fun pausedRelayStoresManualDeletionInOrder() {
        dao.save(Setting("paired", "https://example.invalid"))
        val key = "manual:synthetic"
        dao.queue("config", key, org.json.JSONObject(), 1000)
        dao.queue("config", key, null, 2000)
        val changes = dao.pending()
        assertEquals(2, changes.size)
        assertEquals("null", changes.last().data)
        assertEquals(1L, changes.last().base)
    }

    @Test fun missingPermissionHasOneBackoffAndAnActionableAlert() {
        val noExact = object : ClockDriver by clock { override fun available() = false }
        dao.save(Setting("threshold", "2"))
        dao.save(Setting("telegram", "1"))
        repeat(5) { number ->
            val id = "u$number"
            dao.save(ManualRow(id, "Titolo privato", 1200000, "manual"))
            dao.replaceSpecs("manual:$id", listOf(Spec(id)))
        }
        repeat(2) { dao.reconcile(noExact, band, 120000) }
        assertEquals(1, dao.incidents().single().attempts)
        assertEquals(125000L, dao.nextRetry(120000))
        assertTrue(dao.alerts().isEmpty())
        dao.reconcile(noExact, band, 125000)
        val message = dao.alerts().single().message
        assertTrue("PERMESSO" in message && "Titolo privato" !in message && "(+4)" in message)
        assertEquals(135000L, dao.nextRetry(125000))
        dao.reconcile(clock, band, 125001, force = true)
        assertTrue(dao.alerts().isEmpty() && dao.incidents().isEmpty())
        assertEquals(5, scheduled.size)
    }

    @Test fun noSilentConfirmationWithoutRelayAndNoRewriteOfPast() {
        val row = ManualRow("id", "Prova", 1200000, "manual")
        dao.save(row)
        dao.replaceSpecs("manual:id", listOf(Spec("id", devices = listOf(PHONE, DESKTOP))))
        dao.reconcile(clock, band, 100000)
        assertEquals("offline", dao.programming(scheduled.single(), DESKTOP)?.state)
        dao.reconcile(clock, band, 2200000)
        assertEquals("missed", dao.history().single().outcome)
        dao.save(row.copy(due = 3200000))
        dao.reconcile(clock, band, 2300000)
        assertEquals(1200000L, dao.history().single().due)
        assertTrue(dao.schedule().isEmpty())
    }
}
