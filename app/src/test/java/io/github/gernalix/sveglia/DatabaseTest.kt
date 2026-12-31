package io.github.gernalix.sveglia

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class DatabaseTest {
    private lateinit var db: PhoneDb
    private val dao get() = db.store()

    @Before fun init() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), PhoneDb::class.java)
            .allowMainThreadQueries().build()
    }
    @After fun close() { db.close() }

    @Test fun foreignKeysAndRollback() {
        val event = EventRow("key", "calendar", "remote", "etag", null)
        assertFails { dao.save(event) }
        dao.save(CalRow("calendar", "Test", "UTC", true))
        dao.save(event)
        assertFails {
            db.runInTransaction(Runnable {
                dao.clearEvents("calendar")
                error("Interruzione")
            })
        }
        assertEquals(event, dao.event("key"))
        dao.clearEvents("calendar")
        assertNull(dao.event("key"))
    }
    @Test fun migrateWithoutLosingSettings() {
        val sql = db.openHelper.writableDatabase
        dao.save(Setting("threshold", "8"))
        sql.execSQL("DROP TABLE alerts")
        PhoneDb.upgrade.migrate(sql)
        dao.save(Alert("a", "Prova", 1, 0))
        assertEquals("8", dao.option("threshold"))
        assertEquals("a", dao.alerts().single().id)
        sql.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
    }
}
