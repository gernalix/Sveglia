package io.github.gernalix.sveglia

import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Solo pacchetto QA, su richiesta, solo con certificato effimero per il loopback di prova. */
@RunWith(AndroidJUnit4::class)
class AlarmAcceptance {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context: Context get() = instrumentation.targetContext
    private fun report(event: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("ae", event) })
    }

    private fun waitFor(maxMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + maxMs
        do {
            if (condition()) return true
            SystemClock.sleep(120)
        } while (SystemClock.elapsedRealtime() < deadline)
        return false
    }

    @Test fun physicalAlarm() {
        assumeTrue(context.packageName == "io.github.gernalix.sveglia.qa" && args.getString("audible") == "yes")
        val repo = Repository.get(context)
        check(repo.clock.available()) { "EXACT_PERMISSION_REQUIRED" }
        check(repo.read { option("google") != "1" && !relayEnabled() && schedule().isEmpty() && pending().isEmpty() })
        check(Secret.entries.none(repo.credentials::has))
        val peer = args.getString("qaCertificate")
        val prior = HttpsURLConnection.getDefaultSSLSocketFactory()
        val sdk = SyncEngine(repo)
        val spec = Spec(devices = if (peer == null) listOf(PHONE) else listOf(PHONE, DESKTOP),
            sound = "pulse", vibrate = true, volume = 22)
        val delay = (args.getString("delay")?.toLongOrNull() ?: 12).coerceIn(8, 90)
        var run: String? = null
        try {
            if (peer != null) {
                val port = checkNotNull(args.getString("qaPort")).toInt()
                require(port in 1024..65535)
                val cert = CertificateFactory.getInstance("X.509").generateCertificate(
                    Base64.decode(peer, Base64.NO_WRAP).inputStream()
                )
                val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                    load(null, null)
                    setCertificateEntry("qa.local", cert)
                }
                val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
                val tls = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
                // Questo processo separato accetta solo la CA di prova e mantiene il controllo hostname.
                HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
                repo.credentials.put(Secret.BACKEND, stableId("qa", peer))
                repo.change {
                    save(Setting("device", "phone"))
                    save(Setting("endpoint", "https://127.0.0.1:" + port))
                    save(Setting("cursor", "0"))
                    save(Setting("lastRelay", "0"))
                }
                sdk.relayOnly()
                check(repo.read { incident("relay") == null }) { "RELAY_NOT_READY" }
                report("HTTPS_OK")
            }
            val due = now() + delay * 1000
            val key = executionId(stableId("manual", spec.id), due)
            run = key
            repo.manual(ManualRow(spec.id, "Prova dedicata", due, "manual"), spec)
            check(repo.read { programming(key, PHONE)?.state == "scheduled" }) { "ARM_FAILED" }
            report("ARMED")
            if (peer != null) {
                check(waitFor(6000) {
                    sdk.relayOnly()
                    val found = repo.read { traces(key).any { it.device == DESKTOP && it.state == "scheduled" } }
                    if (!found) SystemClock.sleep(350)
                    found
                }) { "PEER_DID_NOT_ARM" }
                report("DESKTOP_ARMED")
            }
            val display = context.getSystemService(PowerManager::class.java)
            val filter = context.getSystemService(NotificationManager::class.java)
            val connection = context.getSystemService(ConnectivityManager::class.java)
            var screenOn = true
            var network = true
            var dnd = 0
            check(waitFor(delay * 1000 + 10000) {
                if (now() < due) {
                    screenOn = display.isInteractive
                    network = connection.activeNetwork != null
                    dnd = filter.currentInterruptionFilter
                }
                repo.read { past(key)?.started != null }
            }) { "NOT_FIRED" }
            val start = repo.read { checkNotNull(past(key)?.started) }
            report("START offsetMs=" + (start - due) + " interactive=" + screenOn + " connected=" + network + " dnd=" + dnd)
            check(repo.read { past(key)?.error == null }) { "AUDIO_ERROR" }
            if (repo.read { past(key)?.stopped == null }) {
                SystemClock.sleep(1350)
                repo.stop(key)
            }
            check(waitFor(3000) { RingBus.items.value.none { it.run == key } })
            check(repo.read { past(key)?.let { it.outcome == "stopped" && it.requestedBy == PHONE } == true })
            report("LOCAL_STOPPED")
            if (peer != null) {
                check(waitFor(12000) {
                    sdk.relayOnly()
                    val seen = repo.read { traces(key).filter { it.device == DESKTOP }.map { it.state } }
                    if ("stopped" !in seen) SystemClock.sleep(350)
                    "stopped" in seen && "fired" in seen
                }) { "REMOTE_TELEMETRY_MISSING" }
                report("REMOTE_STOP_OBSERVED")
            }
        } finally {
            run?.let { key ->
                if (repo.read { schedule(key)?.state == "active" }) repo.stop(key)
                if (repo.read { schedule(key)?.state == "planned" }) repo.deleteManual(spec.id)
                repo.clock.cancel(key)
                RingBus.silence(key)
                waitFor(2000) { RingBus.items.value.none { it.run == key } }
            }
            if (peer != null) {
                synchronized(repo.networkLock) {
                    repo.change {
                        save(Setting("endpoint", ""))
                        save(Setting("device", ""))
                        pending().forEach { done(it.id) }
                    }
                    repo.credentials.remove(Secret.BACKEND)
                    HttpsURLConnection.setDefaultSSLSocketFactory(prior)
                }
            }
        }
    }
}
