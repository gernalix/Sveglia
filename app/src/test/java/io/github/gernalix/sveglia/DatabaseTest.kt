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
    @Test fun migrateReleasedV2FileWithDisabledAlarmsAndRuleAttribution() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val name = "upgrade-2.db"
        val stream = checkNotNull(javaClass.classLoader!!.getResourceAsStream("io.github.gernalix.sveglia.PhoneDb/2.json"))
        val schema = org.json.JSONObject(stream.bufferedReader().use { it.readText() }).getJSONObject("database")
        ctx.deleteDatabase(name)
        try {
            ctx.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { sql ->
                for (entity in schema.getJSONArray("entities").objects()) {
                    val table = entity.getString("tableName")
                    sql.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    for (index in entity.optJSONArray("indices")?.objects().orEmpty()) {
                        sql.execSQL(index.getString("createSql").replace("\${TABLE_NAME}", table)
                            .replace("\${INDEX_NAME}", index.getString("name")))
                    }
                }
                sql.execSQL("INSERT INTO manual VALUES ('m','Prova',600000,'manual',NULL)")
                sql.execSQL("INSERT INTO rules VALUES ('r','Test',2,1,1,0)")
                sql.execSQL("INSERT INTO history(run,alarm,due,title,origin,rule,targets,outcome) " +
                    "VALUES ('id','a',60000,'Evento','calendar','r','android','stopped')")
                sql.version = 2
            }
            val migrated = Room.databaseBuilder(ctx, PhoneDb::class.java, name)
                .addMigrations(PhoneDb.upgrade3).allowMainThreadQueries().build()
            try {
                val store = migrated.store()
                val manual = checkNotNull(store.manual("m"))
                assertEquals(true, manual.enabled)
                store.save(manual.copy(enabled = false))
                assertEquals(false, store.manual("m")?.enabled)
                assertEquals("Test", store.past("id")?.ruleName)
                assertEquals(0, store.removals().size)
                migrated.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
            } finally { migrated.close() }
        } finally { ctx.deleteDatabase(name) }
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
