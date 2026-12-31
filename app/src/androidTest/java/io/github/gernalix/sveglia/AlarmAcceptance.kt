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
import java.io.File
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

    /** Solo dati sintetici QA. Database, preferenze e righe di log restano nel processo sul telefono. */
    private fun scanLocal(marker: String) {
        val database = context.getDatabasePath("sveglia.db")
        val prefs = File(context.applicationInfo.dataDir, "shared_prefs/private-values.xml")
        check(database.isFile && prefs.isFile)
        val files = listOf(database, File(database.path + "-wal"), File(database.path + "-shm"), prefs)
            .filter { it.isFile }
        files.forEach { file ->
            check(!file.readText(Charsets.ISO_8859_1).contains(marker)) { "PLAINTEXT_IN_QA_STORAGE" }
        }
        // Un segnale innocuo distingue un log accessibile da una risposta vuota.
        val witness = freshId()
        android.util.Log.i("AlarmAcceptance", witness)
        val logs = ProcessBuilder("/system/bin/logcat", "-d", "--uid=" + android.os.Process.myUid())
            .redirectErrorStream(true).start()
        var available = false
        var found = false
        logs.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                if (line.contains(witness)) available = true
                if (line.contains(marker)) found = true
            }
        }
        check(logs.waitFor() == 0 && available) { "QA_LOG_UNAVAILABLE" }
        check(!found) { "PLAINTEXT_IN_QA_LOG" }
        report("QA_PRIVATE_SCAN_OK files=" + files.size + " log=true")
    }

    @Test fun physicalAlarm() {
        assumeTrue(context.packageName == "io.github.gernalix.sveglia.qa" && args.getString("audible") == "yes")
        val repo = Repository.get(context)
        check(repo.clock.available()) { "EXACT_PERMISSION_REQUIRED" }
        check(repo.read { option("google") != "1" && !relayEnabled() && schedule().isEmpty() && pending().isEmpty() })
        check(Secret.entries.none(repo.credentials::has))
        val peer = args.getString("qaCertificate")
        val fromDeepIdle = when (args.getString("fromDeepIdle")) {
            null -> false
            "yes" -> true
            else -> error("INVALID_IDLE_ARGUMENT")
        }
        check(!fromDeepIdle || peer == null) { "IDLE_REQUIRES_LOCAL_QA" }
        val display = context.getSystemService(PowerManager::class.java)
        val prior = HttpsURLConnection.getDefaultSSLSocketFactory()
        val sdk = SyncEngine(repo)
        val spec = Spec(devices = if (peer == null) listOf(PHONE) else listOf(PHONE, DESKTOP),
            sound = "pulse", vibrate = true, volume = 22)
        val delay = (args.getString("delay")?.toLongOrNull() ?: 12).coerceIn(8, 120)
        val duration = (args.getString("ringMs")?.toLongOrNull() ?: 1350).coerceIn(1000, 5000)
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
            if (fromDeepIdle) {
                // Una sveglia imminente può impedire già l'ingresso in Doze profondo.
                // Attendi il riscontro del telefono prima di registrare la sveglia.
                report("WAITING_FOR_DEEP_IDLE")
                check(waitFor(30_000) { !display.isInteractive && display.isDeviceIdleMode }) {
                    "DEEP_IDLE_NOT_OBSERVED"
                }
                SystemClock.sleep(350)
                check(!display.isInteractive && display.isDeviceIdleMode) { "DEEP_IDLE_TRANSIENT" }
            }
            val due = now() + delay * 1000
            val key = executionId(stableId("manual", spec.id), due)
            if (fromDeepIdle) {
                check(!display.isInteractive && display.isDeviceIdleMode) { "DEEP_IDLE_LEFT_EARLY" }
                report("DEEP_IDLE_BEFORE_ARM")
            }
            run = key
            repo.manual(ManualRow(spec.id, "Prova dedicata", due, "manual"), spec)
            check(repo.read { programming(key, PHONE)?.state == "scheduled" }) { "ARM_FAILED" }
            report("ARMED")
            if (fromDeepIdle) report("AFTER_ARM idle=" + display.isDeviceIdleMode)
            if (peer != null) {
                check(waitFor(6000) {
                    sdk.relayOnly()
                    val found = repo.read { traces(key).any { it.device == DESKTOP && it.state == "scheduled" } }
                    if (!found) SystemClock.sleep(350)
                    found
                }) { "PEER_DID_NOT_ARM" }
                report("DESKTOP_ARMED")
            }
            val filter = context.getSystemService(NotificationManager::class.java)
            val connection = context.getSystemService(ConnectivityManager::class.java)
            var screenOn = true
            var idle = false
            var network = true
            var dnd = 0
            check(waitFor(delay * 1000 + 10000) {
                if (now() < due) {
                    screenOn = display.isInteractive
                    idle = display.isDeviceIdleMode
                    network = connection.activeNetwork != null
                    dnd = filter.currentInterruptionFilter
                }
                repo.read { past(key)?.started != null }
            }) { "NOT_FIRED" }
            val start = repo.read { checkNotNull(past(key)?.started) }
            report("START offsetMs=" + (start - due) + " interactive=" + screenOn + " connected=" + network + " dnd=" + dnd + " idle=" + idle)
            check(repo.read { past(key)?.error == null }) { "AUDIO_ERROR" }
            if (repo.read { past(key)?.stopped == null }) {
                SystemClock.sleep(duration)
                val stillActive = RingBus.items.value.any { it.run == key && it.played > 0L && it.error == null }
                repo.stop(key)
                check(stillActive) { "PLAYER_NOT_ACTIVE_AT_STOP" }
                report("ACTIVE_AT_STOP ms=" + duration)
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
                scanLocal(stableId("qa", peer))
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
