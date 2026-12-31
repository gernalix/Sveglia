package io.github.gernalix.sveglia

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONObject

@Entity(tableName = "calendars")
data class CalRow(
    @PrimaryKey val id: String, val name: String, val zone: String, val writable: Boolean,
    val selected: Boolean = false, val cursor: String? = null, val lastFull: Long = 0, val lastSync: Long = 0,
    val error: String? = null,
) {
    fun info() = CalendarInfo(id, name, zone, writable)
}

@Entity(tableName = "events",
    foreignKeys = [ForeignKey(CalRow::class, ["id"], ["calendar"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("calendar", "remote", unique = true)])
data class EventRow(
    @PrimaryKey val key: String, val calendar: String, val remote: String, val etag: String,
    val metadata: String?, val warning: String? = null,
) {
    fun google() = GoogleObject(remote, key, etag, metadata)
}

@Entity(tableName = "occurrences",
    foreignKeys = [
        ForeignKey(EventRow::class, ["key"], ["key"], onDelete = ForeignKey.CASCADE),
        ForeignKey(EventRow::class, ["key"], ["master"], onDelete = ForeignKey.CASCADE),
    ], indices = [Index("master"), Index("start")])
data class OccRow(
    @PrimaryKey val key: String, val master: String?, val original: String?, val title: String, val description: String,
    val place: String, val organizer: String, val start: Long, val end: Long, val zone: String, val allDay: Boolean,
    val kind: String,
) {
    fun value(event: EventRow, series: EventRow?) = Occurrence(event.calendar, event.remote, series?.remote, original,
        title, description, place, organizer, start, end, zone, allDay, kind, event.etag)
}

@Entity(tableName = "policies")
data class PolicyRow(@PrimaryKey val key: String, val revision: Long, val inherit: Boolean,
                     val state: String, val source: String, val issue: String? = null)

@Entity(tableName = "rules")
data class RuleRow(@PrimaryKey val id: String, val name: String, val priority: Int,
                   val enabled: Boolean, val matchAny: Boolean, val exclude: Boolean)

@Entity(tableName = "conditions", primaryKeys = ["rule", "position"],
    foreignKeys = [ForeignKey(RuleRow::class, ["id"], ["rule"], onDelete = ForeignKey.CASCADE)])
data class ConditionRow(val rule: String, val position: Int, val field: String, val value: String, val negate: Boolean)

@Entity(tableName = "manual", indices = [Index("owner")])
data class ManualRow(@PrimaryKey val id: String, val title: String, val due: Long,
                     val origin: String, val owner: String? = null, @ColumnInfo(defaultValue = "1") val enabled: Boolean = true)

@Entity(tableName = "specs", primaryKeys = ["parent", "id"])
data class SpecRow(
    val parent: String, val id: String, val position: Int, val anchor: String, val minutes: Int, val sound: String,
    val vibrate: Boolean, val volume: Int, val syncStop: Boolean,
)

@Entity(tableName = "devices")
data class DeviceRow(@PrimaryKey val id: String, val name: String, val seen: Long? = null)

@Entity(tableName = "targets", primaryKeys = ["parent", "spec", "device"],
    foreignKeys = [
        ForeignKey(SpecRow::class, ["parent", "id"], ["parent", "spec"], onDelete = ForeignKey.CASCADE),
        ForeignKey(DeviceRow::class, ["id"], ["device"], onDelete = ForeignKey.CASCADE),
    ], indices = [Index("device")])
data class TargetRow(val parent: String, val spec: String, val device: String, val position: Int)

@Entity(tableName = "schedule", indices = [Index("due"), Index("alarm", unique = true)])
data class Scheduled(
    @PrimaryKey val run: String, val alarm: String, val title: String, val due: Long, val config: String,
    val origin: String, val occurrence: String?, val rule: String?, val state: String = "planned",
) {
    fun spec() = Spec.parse(JSONObject(config))
    companion object {
        fun from(p: Plan) = Scheduled(p.runId, p.alarmId, p.title, p.at, p.spec.json().toString(),
            p.origin, p.occurrence, p.rule)
    }
}

@Entity(tableName = "programming", primaryKeys = ["run", "device"],
    foreignKeys = [
        ForeignKey(Scheduled::class, ["run"], ["run"], onDelete = ForeignKey.CASCADE),
        ForeignKey(DeviceRow::class, ["id"], ["device"], onDelete = ForeignKey.CASCADE),
    ], indices = [Index("device")])
data class Programming(val run: String, val device: String, val state: String, val detail: String?, val changed: Long)

@Entity(tableName = "history", indices = [Index("alarm"), Index("due")])
data class Past(
    @PrimaryKey val run: String, val alarm: String, val due: Long, val title: String, val origin: String,
    val occurrence: String?, val rule: String?, val targets: String, val outcome: String,
    val started: Long? = null, val stopped: Long? = null, val requestedBy: String? = null, val requested: Long? = null,
    val error: String? = null, val ruleName: String? = null,
) {
    companion object {
        fun from(s: Scheduled, outcome: String) = Past(s.run, s.alarm, s.due, s.title, s.origin, s.occurrence,
            s.rule, s.spec().devices.joinToString(","), outcome)
    }
}

@Entity(tableName = "telemetry", indices = [Index("run"), Index("device")],
    foreignKeys = [ForeignKey(DeviceRow::class, ["id"], ["device"])])
data class Trace(@PrimaryKey val id: String, val run: String, val device: String, val state: String,
                 val at: Long, val error: String? = null)

@Entity(tableName = "stops")
data class StopRow(@PrimaryKey val run: String, val device: String, val at: Long)

@Entity(tableName = "band")
data class BandRow(@PrimaryKey val run: String, val tag: String, val due: Long, val zone: String,
                   val sent: Long, val address: String, val app: String)

@Entity(tableName = "band_removals", primaryKeys = ["run", "address", "app"])
data class BandRemoval(val run: String, val tag: String, val due: Long, val zone: String,
                       val sent: Long, val address: String, val app: String) {
    fun original() = BandRow(run, tag, due, zone, sent, address, app)
}

@Entity(tableName = "heads")
data class Head(@PrimaryKey val key: String, val revision: Long, val conflict: String? = null)

@Entity(tableName = "outbox", indices = [Index("nextTry"), Index("key")])
data class Pending(
    @PrimaryKey val id: String, val kind: String, val key: String, val data: String, val base: Long, val created: Long,
    val attempts: Int = 0, val nextTry: Long = 0, val error: String? = null,
)

@Entity(tableName = "receipts")
data class Receipt(@PrimaryKey val id: String, val key: String, val state: String, val at: Long, val sent: Long)

@Entity(tableName = "attempts", indices = [Index("operation")])
data class Attempt(@PrimaryKey(autoGenerate = true) val id: Long = 0, val operation: String, val at: Long,
                   val number: Int, val error: String)

@Entity(tableName = "incidents")
data class Incident(@PrimaryKey val id: String, val subject: String, val target: String, val operation: String,
                    val attempts: Int, val error: String, val nextTry: Long, val alerted: Boolean)

@Entity(tableName = "alerts")
data class Alert(@PrimaryKey val id: String, val message: String, val nextTry: Long, val attempts: Int)

@Entity(tableName = "grants")
data class AppGrant(@PrimaryKey val app: String, val digest: String, val manage: Boolean, val immediate: Boolean, val stop: Boolean)

@Entity(tableName = "settings")
data class Setting(@PrimaryKey val name: String, val value: String)

@Dao
interface Store {
    @Upsert fun save(row: CalRow)
    @Upsert fun save(row: EventRow)
    @Upsert fun save(row: OccRow)
    @Upsert fun save(row: PolicyRow)
    @Upsert fun save(row: RuleRow)
    @Upsert fun save(row: ConditionRow)
    @Upsert fun save(row: ManualRow)
    @Upsert fun save(row: SpecRow)
    @Upsert fun save(row: TargetRow)
    @Upsert fun save(row: DeviceRow)
    @Upsert fun save(row: Scheduled)
    @Upsert fun save(row: Programming)
    @Upsert fun save(row: Past)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun trace(row: Trace): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun mark(row: StopRow): Long
    @Upsert fun save(row: BandRow)
    @Upsert fun save(row: BandRemoval)
    @Query("SELECT * FROM band_removals") fun removals(): List<BandRemoval>
    @Query("DELETE FROM band_removals WHERE run=:run AND address=:address AND app=:app")
    fun forgetRemoval(run: String, address: String, app: String)
    @Upsert fun save(row: Head)
    @Upsert fun save(row: Pending)
    @Upsert fun save(row: Receipt)
    @Insert fun save(row: Attempt)
    @Upsert fun save(row: Incident)
    @Upsert fun save(row: Alert)
    @Upsert fun save(row: AppGrant)
    @Upsert fun save(row: Setting)

    @Query("SELECT * FROM calendars ORDER BY name") fun calendars(): List<CalRow>
    @Query("SELECT * FROM calendars WHERE id=:id") fun calendar(id: String): CalRow?
    @Query("SELECT * FROM events") fun events(): List<EventRow>
    @Query("SELECT * FROM events WHERE key=:key") fun event(key: String): EventRow?
    @Query("DELETE FROM events WHERE calendar=:id") fun clearEvents(id: String)
    @Query("DELETE FROM events WHERE calendar=:calendar AND remote=:remote AND key!=:key")
    fun removeReplaced(calendar: String, remote: String, key: String)
    @Query("DELETE FROM events WHERE calendar=:id AND (remote=:remote OR key IN (SELECT key FROM occurrences WHERE master IN (SELECT key FROM events WHERE calendar=:id AND remote=:remote)))")
    fun removeEvent(id: String, remote: String)
    @Query("SELECT * FROM occurrences ORDER BY start") fun occurrences(): List<OccRow>
    @Query("SELECT * FROM policies") fun policies(): List<PolicyRow>
    @Query("SELECT * FROM policies WHERE key=:key") fun policy(key: String): PolicyRow?
    @Query("DELETE FROM policies WHERE key=:key") fun removePolicy(key: String)
    @Query("SELECT * FROM rules ORDER BY priority DESC, id") fun rules(): List<RuleRow>
    @Query("DELETE FROM rules WHERE id=:id") fun removeRule(id: String)
    @Query("SELECT * FROM conditions ORDER BY position") fun conditions(): List<ConditionRow>
    @Query("SELECT * FROM manual") fun manual(): List<ManualRow>
    @Query("SELECT * FROM manual WHERE id=:id") fun manual(id: String): ManualRow?
    @Query("DELETE FROM manual WHERE id=:id") fun removeManual(id: String)
    @Query("SELECT * FROM specs ORDER BY position") fun specs(): List<SpecRow>
    @Query("SELECT * FROM targets ORDER BY position") fun targets(): List<TargetRow>
    @Query("DELETE FROM specs WHERE parent=:parent") fun clearSpecs(parent: String)
    @Query("SELECT * FROM devices") fun devices(): List<DeviceRow>
    @Query("SELECT * FROM schedule ORDER BY due") fun schedule(): List<Scheduled>
    @Query("SELECT * FROM schedule WHERE run=:run") fun schedule(run: String): Scheduled?
    @Query("DELETE FROM schedule WHERE run=:run") fun unschedule(run: String)
    @Query("SELECT * FROM programming") fun programming(): List<Programming>
    @Query("SELECT * FROM programming WHERE run=:run AND device=:device") fun programming(run: String, device: String): Programming?
    @Query("DELETE FROM programming WHERE run=:run AND device=:device") fun removeProgramming(run: String, device: String)
    @Query("SELECT * FROM history ORDER BY due DESC") fun history(): List<Past>
    @Query("SELECT * FROM history WHERE run=:run") fun past(run: String): Past?
    @Query("SELECT * FROM history WHERE alarm=:alarm ORDER BY due DESC LIMIT 1") fun pastAlarm(alarm: String): Past?
    @Query("SELECT * FROM telemetry ORDER BY at") fun traces(): List<Trace>
    @Query("SELECT * FROM telemetry WHERE run=:run ORDER BY at") fun traces(run: String): List<Trace>
    @Query("SELECT * FROM stops WHERE run=:run") fun stop(run: String): StopRow?
    @Query("SELECT * FROM band ORDER BY due") fun band(): List<BandRow>
    @Query("DELETE FROM band WHERE run=:run") fun forgetBand(run: String)
    @Query("DELETE FROM heads") fun clearPeerRevisions()
    @Query("DELETE FROM receipts") fun clearPeerReceipts()
    @Query("DELETE FROM settings WHERE name IN ('endpoint','paired','device','cursor','lastRelay')") fun clearPeerSettings()
    @Query("SELECT IFNULL(MAX(rowid),0) FROM telemetry") fun lastTracePosition(): Long
    @Query("SELECT * FROM telemetry WHERE run=:run AND device='fedora' AND rowid>:since ORDER BY rowid DESC LIMIT 1")
    fun latestDesktop(run: String, since: Long): Trace?
    @Query("SELECT * FROM heads WHERE key=:key") fun head(key: String): Head?
    @Query("SELECT * FROM heads WHERE conflict IS NOT NULL") fun conflicts(): List<Head>
    @Query("SELECT * FROM outbox ORDER BY kind='stop' DESC,created,rowid") fun pending(): List<Pending>
    @Query("SELECT * FROM outbox WHERE id=:id") fun pending(id: String): Pending?
    @Query("DELETE FROM outbox WHERE id=:id") fun done(id: String)
    @Query("SELECT * FROM receipts WHERE id=:id") fun receipt(id: String): Receipt?
    @Query("SELECT * FROM receipts WHERE state IN ('sent','received')") fun awaiting(): List<Receipt>
    @Query("SELECT * FROM incidents") fun incidents(): List<Incident>
    @Query("SELECT * FROM incidents WHERE id=:id") fun incident(id: String): Incident?
    @Query("DELETE FROM incidents WHERE id=:id") fun resolve(id: String)
    @Query("SELECT * FROM alerts ORDER BY rowid") fun alerts(): List<Alert>
    @Query("DELETE FROM alerts WHERE id=:id") fun dropAlert(id: String): Int
    @Query("SELECT * FROM grants") fun grants(): List<AppGrant>
    @Query("SELECT * FROM grants WHERE app=:app") fun grant(app: String): AppGrant?
    @Query("DELETE FROM grants WHERE app=:app") fun revoke(app: String)
    @Query("SELECT * FROM settings") fun settings(): List<Setting>
    @Query("SELECT value FROM settings WHERE name=:name") fun option(name: String): String?
}

@Database(
    entities = [CalRow::class, EventRow::class, OccRow::class, PolicyRow::class, RuleRow::class,
        ConditionRow::class, ManualRow::class, SpecRow::class, TargetRow::class, DeviceRow::class,
        Scheduled::class, Programming::class, Past::class, Trace::class, StopRow::class, BandRow::class, BandRemoval::class,
        Head::class, Pending::class, Receipt::class, Attempt::class, Incident::class, Alert::class,
        AppGrant::class, Setting::class],
    version = 3, exportSchema = true,
)
abstract class PhoneDb : RoomDatabase() {
    abstract fun store(): Store
    companion object {
        val upgrade = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS alerts (id TEXT NOT NULL PRIMARY KEY, message TEXT NOT NULL, nextTry INTEGER NOT NULL, attempts INTEGER NOT NULL)")
            }
        }
        val upgrade3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE manual ADD COLUMN enabled INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE history ADD COLUMN ruleName TEXT")
                db.execSQL("UPDATE history SET ruleName=(SELECT name FROM rules WHERE rules.id=history.rule) WHERE rule IS NOT NULL")
                db.execSQL("CREATE TABLE band_removals (run TEXT NOT NULL, tag TEXT NOT NULL, due INTEGER NOT NULL, " +
                    "zone TEXT NOT NULL, sent INTEGER NOT NULL, address TEXT NOT NULL, app TEXT NOT NULL, PRIMARY KEY(run,address,app))")
            }
        }
        fun open(context: Context) = Room.databaseBuilder(context, PhoneDb::class.java, "sveglia.db")
            .addMigrations(upgrade, upgrade3).build()
    }
}
