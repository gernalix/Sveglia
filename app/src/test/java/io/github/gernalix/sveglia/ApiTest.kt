package io.github.gernalix.sveglia

import android.content.Context
import androidx.core.os.bundleOf
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.FutureTask
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
@LooperMode(LooperMode.Mode.PAUSED)
class ApiTest {
    @Test fun callerPolicy() {
        val app = Caller("com.example.sample", "sig", "Test")
        val grant = AppGrant(app.app, app.digest, manage = true, immediate = false, stop = false)
        assertTrue(grant.permits(app, "v1.create"))
        assertFalse(grant.permits(app, "v1.fire"))
        assertFalse(grant.permits(app, "v1.stop"))
        assertFalse(grant.permits(app.copy(digest = "other"), "v1.status"))
        assertFalse(grant.permits(app.copy(app = "com.example.other"), "v1.update"))
        assertFalse(grant.permits(app, "v2.create"))
    }

    @Test fun createReadChangeStopAndRevoke() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        val task = FutureTask<Unit> {
            val repo = Repository.get(ApplicationProvider.getApplicationContext<Context>())
            val app = Caller("com.example.sample", "sig", "Test")
            val other = Caller("com.example.other", "other", "Other")
            val api = ExternalApi(repo)
            fun runAs(caller: Caller, method: String, key: String = "one") =
                api.dispatch(caller, "v1.$method", key, bundleOf("at" to now() + 120000L)).getString("state")
            assertEquals("denied", runAs(app, "create"))
            repo.change {
                save(AppGrant(app.app, app.digest, true, true, true))
                save(AppGrant(other.app, other.digest, true, true, true))
            }
            assertEquals("scheduled", runAs(app, "create"))
            assertEquals("scheduled", runAs(app, "create"))
            assertEquals(1, repo.read { schedule().size })
            assertEquals("not_found", runAs(other, "status"))
            assertEquals("not_found", runAs(other, "update"))
            assertEquals("scheduled", runAs(app, "update"))
            repo.disableManual(app.key("one"))
            assertEquals("disabled", runAs(app, "status"))
            assertEquals("disabled", runAs(app, "update"))
            assertEquals("disabled", runAs(app, "fire"))
            assertTrue(repo.read { schedule().isEmpty() })
            assertEquals("cancelled", runAs(app, "cancel"))
            assertEquals("not_found", runAs(app, "status"))
            assertEquals("scheduled", runAs(app, "fire", "instant"))
            repo.change {
                val row = schedule().single()
                save(row.copy(state = "active"))
                save(Past.from(row, "fired").copy(started = now()))
            }
            assertEquals("not_found", runAs(other, "stop", "instant"))
            assertEquals("stopped", runAs(app, "stop", "instant"))
            repo.change { revoke(app.app) }
            assertEquals("denied", runAs(app, "status"))
        }
        Thread(task).start()
        task.get()
    }
}
