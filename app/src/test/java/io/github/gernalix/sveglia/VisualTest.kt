package io.github.gernalix.sveglia

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
    @Test fun screens() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val ui = Ui(Repository.get(activity), activity.lifecycleScope)
        val tomorrow = LocalDate.now().plusDays(1).atTime(7, 30).atZone(uiZone).toInstant().toEpochMilli()
        val alarms = listOf("Visita di esempio", "Colazione", "Riunione di prova").mapIndexed { i, title ->
            Scheduled.from(Plan("a$i", title, tomorrow + i * 3600000, Spec("s$i", devices = if (i == 0) targets else listOf(PHONE)),
                if (i == 0) "calendar" else "manual"))
        }
        val devices = listOf(DeviceRow(PHONE, "Telefono"), DeviceRow(DESKTOP, "Fedora"), DeviceRow(BAND, "Mi Band"))
        val data = Snapshot(agenda = alarms, devices = devices, states = alarms.flatMap { alarm ->
            alarm.spec().devices.map { d -> Programming(alarm.run, d, if (d == BAND) "unverified" else "scheduled", null, 1) }
        })
        activity.setContent { EverywhereTheme { Home(ui, data, reliability(activity), {}, {}) } }
        for (page in Page.entries) {
            ui.go(page)
            val root = activity.window.decorView
            shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
            root.measure(View.MeasureSpec.makeMeasureSpec(824, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1700, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 824, 1700)
            shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
            val bitmap = Bitmap.createBitmap(824, 1700, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val output = File("build/visuals/" + page.name.lowercase() + ".png")
            output.parentFile!!.mkdirs()
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue(output.length() > 9000L)
            bitmap.recycle()
        }
        controller.pause().stop().destroy()
    }
}
