package io.github.gernalix.sveglia

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.lifecycleScope
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue

/** Disegno offscreen in JVM su dati sintetici. Nessun dispositivo o servizio remoto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w412dp-h850dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class VisualTest {
    @Test fun screens() = drawPages(824, 1700, 1f, "", Page.entries)

    @Test @Config(qualifiers = "+night")
    fun night() = drawPages(824, 1700, 1f, "-night", listOf(Page.AGENDA, Page.HISTORY))

    @Test fun largeType() = drawPages(680, 1500, 1.55f, "-large", listOf(Page.AGENDA))

    private fun drawPages(width: Int, height: Int, scale: Float, suffix: String, pages: List<Page>) {
        val tomorrow = LocalDate.now().plusDays(1).atTime(10, 0).atZone(uiZone).toInstant().toEpochMilli()
        val cal = CalRow("test", "Personale", uiZone.id, true, true, lastSync = now() - 300000)
        fun event(id: String, title: String, start: Long, series: String? = null) =
            Occurrence(cal.id, id, series, if (series == null) null else start.toString(), title, "", "", "",
                start, start + 3600000, cal.zone, false)
        val appointment = event("event", "Visita medica", tomorrow)
        val meeting = event("group", "Riunione di progetto", tomorrow + 4 * 3600000, "weekly")
        val reminders = Policy(appointment.key, 1, listOf(Spec("first", minutes = -120, devices = targets),
            Spec("second", minutes = -30)))
        val rules = listOf(
            Rule("trip", "Viaggi in treno", 10, conditions = listOf(Condition("keywords", "treno, stazione")),
                alarms = listOf(Spec("pack", minutes = -90), Spec("leave", minutes = -30))),
            Rule("group", "Lavoro", 5, conditions = listOf(Condition("title", "Riunione"), Condition("time", "09:00-18:00")),
                alarms = listOf(Spec("ready", minutes = -15, devices = listOf(PHONE, DESKTOP)))),
            Rule("free", "Giorni di riposo", 3, enabled = false, exclude = true,
                conditions = listOf(Condition("title", "Ferie")), alarms = emptyList()))
        val row = ManualRow("evening", "Corso di fotografia", tomorrow + 8 * 3600000, "manual")
        val catalog = Catalog(items = listOf(appointment, meeting), policies = mapOf(appointment.key to reminders),
            rules = rules, manual = mapOf(row.id to (row to Spec(row.id))))
        val alarms = catalog.plans().sortedBy { it.at }.map { Scheduled.from(it) }
        val devices = listOf(DeviceRow(PHONE, "Telefono"), DeviceRow(DESKTOP, "Fedora", now() - 10000), DeviceRow(BAND, "Mi Band"))
        val past = listOf("Sveglia del mattino", "Treno per Milano", "Corso di fotografia").mapIndexed { i, title ->
            val due = tomorrow - 2 * DAY - i * 7 * 3600000
            val plan = Plan("past" + i, title, due, Spec("history" + i), "manual")
            Past.from(Scheduled.from(plan), "stopped").copy(started = due + 300, stopped = due + 8800, requestedBy = PHONE)
        }
        val data = Snapshot(catalog = catalog, agenda = alarms, devices = devices,
            calendars = listOf(cal), settings = mapOf("google" to "1", "bandEnabled" to "1"), installed = "2026.12",
            history = past, traces = past.flatMap {
                listOf(Trace(it.run + "a", it.run, PHONE, "fired", checkNotNull(it.started)),
                    Trace(it.run + "b", it.run, PHONE, "stopped", checkNotNull(it.stopped)))
            }, states = alarms.flatMap { alarm ->
                alarm.spec().devices.map { d -> Programming(alarm.run, d, if (d == BAND) "unverified" else "scheduled", null, 1) }
            })
        val pictures = mutableSetOf<Int>()
        for (page in pages) {
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity = controller.get()
            val ui = Ui(Repository.get(activity), activity.lifecycleScope).apply { go(page) }
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(2f, scale)) {
                    EverywhereTheme { Home(ui, data, if (ui.page == Page.SETTINGS) reliability(activity) else emptyList(), {}, {}) }
                }
            }
            val root = activity.window.decorView
            shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val output = File("build/visuals/" + page.name.lowercase() + suffix + ".png")
            output.parentFile!!.mkdirs()
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue(output.length() > 9000L)
            bitmap.recycle()
            controller.pause().stop().destroy()
            assertTrue(pictures.add(output.readBytes().contentHashCode()), "Schermata ripetuta: " + page.name)
        }
    }
}
