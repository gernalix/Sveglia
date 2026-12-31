package io.github.gernalix.sveglia

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class GadgetbridgeTest {
    @Test fun onlyExplicitNonRecurringAlarmAndOwnedTitleDismissAreBroadcast() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val bridge = Gadgetbridge(ctx)
        assertFalse(bridge.available(GADGETBRIDGE))
        shadowOf(ctx.packageManager).installPackage(PackageInfo().apply {
            packageName = GADGETBRIDGE
            versionName = "test"
            applicationInfo = ApplicationInfo().apply { packageName = GADGETBRIDGE }
        })
        assertTrue(bridge.available(GADGETBRIDGE))
        val row = BandRow("run", bandTag("unit", "run"), 600000, "UTC", 60000,
            List(6) { "A" + it }.joinToString(":"), GADGETBRIDGE)
        assertEquals(32, row.tag.length)
        assertFails { bridge.dismiss(row.copy(tag = row.tag.dropLast(1))) }
        assertFails { bridge.set(row.copy(tag = row.tag + "abc"), BandTime(8, 15)) }
        bridge.set(row, BandTime(8, 15))
        bridge.dismiss(row)
        assertFails { bridge.dismiss(row.copy(tag = "SV-")) }
        assertFails { bridge.set(row.copy(app = "org.example.other"), BandTime(8, 30)) }
        val intents = shadowOf(ctx).broadcastIntents.filter { it.action in setOf(ACTION_SET, ACTION_DISMISS) }
        assertEquals(listOf(ACTION_SET, ACTION_DISMISS), intents.map { it.action })
        for (intent in intents) {
            assertEquals(GADGETBRIDGE, intent.`package`)
            assertEquals(row.address, intent.getStringExtra("device"))
            assertEquals(row.tag, intent.getStringExtra("title"))
        }
        assertEquals(8, intents.first().getIntExtra("hour", -1))
        assertEquals(15, intents.first().getIntExtra("minutes", -1))
        assertFalse(intents.first().hasExtra("days"))
        assertEquals("title", intents.last().getStringExtra("mode"))
        assertFalse(intents.last().hasExtra("hour"))
    }
}
