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
