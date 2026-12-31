package io.github.gernalix.sveglia

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/** Pagine sintetiche comuni a Fedora. Room isolato, AlarmManager reale e nessuna richiesta di rete. */
@RunWith(AndroidJUnit4::class)
class CalendarAcceptance {
    @Test fun eightRevisions() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = InstrumentationRegistry.getArguments().getString("calendarFixture")
        assumeTrue(context.packageName == "io.github.gernalix.sveglia.qa" && fixture != null)
        val compressed = Base64.decode(checkNotNull(fixture), Base64.URL_SAFE)
        require(compressed.size <= 8192)
        val bytes = ByteArray(32768)
        val count = GZIPInputStream(compressed.inputStream()).use { input ->
            var used = 0
            while (true) {
                require(used < bytes.size)
                val n = input.read(bytes, used, bytes.size - used)
                if (n < 0) break
                used += n
            }
            used
        }
        val data = JSONObject(String(bytes, 0, count, Charsets.UTF_8))
        val at = data.getLong("at")
        require(abs(now() - at) < 120_000L)
        val steps = data.getJSONArray("steps")
        require(steps.length() == 8)
        val clock = AndroidClock(context)
        val journal = DirectJournal(context)
        check(clock.available()) { "EXACT_PERMISSION_REQUIRED" }
        check(journal.all().isEmpty()) { "BUSY" }
        val touched = mutableSetOf<String>()
        val guarded = object : ClockDriver by clock {
            override fun schedule(row: Scheduled) {
                check(row.due in (now() + 3_600_000L)..(now() + 3 * DAY))
                check(row.spec().devices == listOf(PHONE, DESKTOP))
                touched.add(row.run)
                clock.schedule(row)
            }
        }
        fun exists(run: String) = PendingIntent.getBroadcast(context, 0,
            Intent(context, ClockReceiver::class.java).setAction(RING).setData(runUri(run)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) != null
        val cal = CalRow("calendar-qa.invalid", "Prova", "UTC", true, true)
        val db = Room.inMemoryDatabaseBuilder(context, PhoneDb::class.java).build()
        try {
            val store = db.store()
            targets.forEach { store.save(DeviceRow(it, it)) }
            store.save(Setting("installation", freshId()))
            store.save(cal)
            var cursor: String? = null
            for (i in 0 until steps.length()) {
                val step = steps.getJSONObject(i)
                val feed = CalendarFeed { method, path, _, _ ->
                    check(method == "GET")
                    if (path == eventPath(cal.id, "seriesqa")) step.getJSONObject("master")
                    else {
                        check(path.startsWith(eventPath(cal.id) + "?"))
                        check(if (i == 0) "syncToken=" !in path else "syncToken=page$i" in path)
                        step.getJSONObject("page")
                    }
                }
                val batch = feed.download(cal.info(), cursor, at + i)
                cursor = batch.cursor
                db.runInTransaction(Runnable {
                    store.applyBatch(checkNotNull(store.calendar(cal.id)), batch, "synthetic", at + i)
                    store.reconcile(guarded, Gadgetbridge(context), at + i)
                })
                val rows = store.schedule().sortedBy { it.run }
                val expected = step.getJSONArray("expected")
                check(expected.length() == rows.size)
                rows.forEachIndexed { index, row ->
                    val pair = expected.getJSONArray(index)
                    check(row.run == pair.getString(0) && row.due == pair.getLong(1))
                    check(store.programming(row.run, PHONE)?.state == "scheduled")
                    check(journal.get(row.run)?.due == row.due)
                }
                check(journal.all().map { it.run }.sorted() == rows.map { it.run })
                check(touched.filter(::exists).sorted() == rows.map { it.run })
                check(store.history().isEmpty())
            }
            check(store.schedule().isEmpty() && store.occurrences().isEmpty())
        } finally {
            try { touched.forEach(clock::cancel) } finally { db.close() }
        }
        check(journal.all().isEmpty() && touched.none(::exists))
        instrumentation.sendStatus(2, Bundle().apply { putString("ae", "CALENDAR_8_CLEAN") })
    }
}
