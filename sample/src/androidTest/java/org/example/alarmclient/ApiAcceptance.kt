package org.example.alarmclient

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Verifica tramite Binder da un altro UID. Non richiede o concede mai permessi al posto dell'utente. */
@RunWith(AndroidJUnit4::class)
class ApiAcceptance {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val api by lazy { AlarmClient(context, isolatedQa = true) }
    private val args get() = InstrumentationRegistry.getArguments()

    @Test fun noAccess() {
        assumeTrue(context.packageName == "org.example.alarmclient.qa" && args.getString("mode") == "denied")
        val key = UUID.randomUUID().toString()
        assertEquals("denied", api.call("status", key).getString("state"))
        assertEquals("denied", api.call("stop", key).getString("state"))
    }

    @Test fun manageOwnAlarm() {
        assumeTrue(context.packageName == "org.example.alarmclient.qa" && args.getString("mode") == "manage")
        val key = UUID.randomUUID().toString()
        val at = System.currentTimeMillis() + 3600000
        assertEquals("not_found", api.call("status", key).getString("state"))
        try {
            assertEquals("scheduled", api.call("create", key, "Prova API", at).getString("state"))
            assertEquals("scheduled", api.call("create", key, "Prova API", at).getString("state"))
            assertEquals(at, api.call("status", key).getLong("at"))
            assertEquals("scheduled", api.call("update", key, at = at + 60000).getString("state"))
            assertEquals(at + 60000, api.call("status", key).getLong("at"))
        } finally {
            api.call("cancel", key)
        }
        assertEquals("not_found", api.call("status", key).getString("state"))
    }

    @Test fun immediateAndStop() {
        assumeTrue(context.packageName == "org.example.alarmclient.qa" && args.getString("mode") == "ring" &&
            args.getString("audible") == "yes")
        val key = UUID.randomUUID().toString()
        // Il permesso per lo stop va verificato prima di armare la sveglia.
        assertEquals("not_found", api.call("stop", key).getString("state"))
        try {
            assertEquals("scheduled", api.call("fire", key, "Prova immediata API").getString("state"))
            val deadline = SystemClock.elapsedRealtime() + 12000L
            while (api.call("status", key).getString("state") != "ringing") {
                check(SystemClock.elapsedRealtime() < deadline) { "Attivazione non osservata" }
                SystemClock.sleep(120)
            }
            SystemClock.sleep(1350)
        } finally {
            api.call("stop", key)
            if (api.call("status", key).getString("state") != "stopped") api.call("cancel", key)
        }
        val state = api.call("status", key)
        assertEquals("stopped", state.getString("state"))
        check(state.getLong("started") > 0L && state.getLong("stopped") >= state.getLong("started"))
    }
}
