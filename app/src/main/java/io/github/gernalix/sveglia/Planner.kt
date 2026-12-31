package io.github.gernalix.sveglia

import java.time.ZoneId

interface ClockDriver {
    fun available(): Boolean
    fun schedule(row: Scheduled)
    fun cancel(run: String)
}

interface BandDriver {
    fun available(app: String): Boolean
    fun set(row: BandRow, time: BandTime)
    fun dismiss(row: BandRow)
}

fun Store.deviceStatus(run: String, device: String, state: String, detail: String?, at: Long) {
    val old = programming(run, device)
    if (old?.state != state || old.detail != detail) save(Programming(run, device, state, detail, at))
}

/** A ogni passaggio il DB resta la fonte autorevole. Un intent obsoleto non è eseguibile. */
fun Store.reconcile(clock: ClockDriver, band: BandDriver, at: Long, force: Boolean = false, reconnect: Boolean = false) {
    val desired = catalog().plans().associateBy { it.runId }
    val existing = schedule().associateBy { it.run }
    val fired = history().filter { it.outcome != "cancelled" }.mapTo(mutableSetOf()) { it.alarm }
    for (row in existing.values) {
        if (row.state == "active") continue
        val updated = desired[row.run]
        when {
            updated == null -> {
                if (PHONE in row.spec().devices) clock.cancel(row.run)
                unschedule(row.run)
                recover("phone:" + row.run, at)
                recover("band-set:" + row.run, at)
                observe(row.run, "cancelled", at)
            }
            row.due < at - GRACE || row.due <= at && PHONE !in row.spec().devices -> {
                val remote = traces(row.run).filter { it.device == DESKTOP }
                val missed = PHONE in row.spec().devices
                val observed = remote.any { it.state == "fired" }
                val state = when {
                    missed -> "missed"
                    observed -> if (remote.any { it.state == "stopped" }) "stopped" else "fired"
                    remote.any { it.state == "missed" } -> "missed"
                    else -> "unverified"
                }
                if (past(row.run) == null) save(snapshotHistory(row, state))
                fired.add(row.alarm)
                listOf("phone:", "band-set:").forEach { prefix ->
                    dropAlert(prefix + row.run); resolve(prefix + row.run)
                }
                if (missed) {
                    clock.cancel(row.run)
                    observe(row.run, "missed", at)
                }
                unschedule(row.run)
            }
        }
    }
    val hasExact = clock.available()
    val seen = devices().firstOrNull { it.id == DESKTOP }?.seen
    val isLinked = relayEnabled()
    val denied = mutableListOf<Scheduled>()
    for (plan in desired.values.sortedBy { it.at }) {
        if (plan.alarmId in fired || plan.at < at - GRACE || (plan.spec.syncStop && stop(plan.runId) != null)) continue
        val row = Scheduled.from(plan)
        val old = existing[row.run]
        if (old?.state == "active" || (row.due <= at && PHONE !in plan.spec.devices)) continue
        if (row != old) {
            save(row)
            targets.filter { it !in plan.spec.devices }.forEach { target ->
                if (target == PHONE && old != null && PHONE in old.spec().devices) clock.cancel(row.run)
                if (target == PHONE) recover("phone:" + row.run, at)
                if (target == BAND) recover("band-set:" + row.run, at)
                removeProgramming(row.run, target)
            }
        }
        if (PHONE in plan.spec.devices) {
            val scheduled = programming(row.run, PHONE)?.state == "scheduled"
            if (!hasExact) {
                deviceStatus(row.run, PHONE, "failed", "Autorizza sveglie e promemoria", at)
                denied += row
            } else if (force || old != row || !scheduled) {
                val result = runCatching { clock.schedule(row) }
                if (result.isSuccess) {
                    deviceStatus(row.run, PHONE, "scheduled", null, at)
                    if (!scheduled || old != row) observe(row.run, "scheduled", at)
                    recover("phone:" + row.run, at)
                } else {
                    deviceStatus(row.run, PHONE, "failed", "Programmazione Android rifiutata", at)
                    if ((incident("phone:" + row.run)?.nextTry ?: 0) <= at)
                        fail("phone:" + row.run, "Allarme " + row.run.take(12), "Android", "programmazione", "ALARM_MANAGER", at)
                }
            }
        }
        if (DESKTOP in plan.spec.devices) {
            val last = latestPeer(row.run)
            when {
                last?.state == "failed" -> deviceStatus(row.run, DESKTOP, "failed", last.error, at)
                !isLinked && row.occurrence == null -> deviceStatus(row.run, DESKTOP, "offline", "Configura il relay", at)
                !isLinked -> deviceStatus(row.run, DESKTOP, "unverified", "Calendar senza telemetria", at)
                last?.state == "scheduled" -> deviceStatus(row.run, DESKTOP, "scheduled",
                    if (seen != null && at - seen > 120_000L) "Ultima conferma ricevuta, dispositivo ora offline" else null, at)
                seen == null || at - seen > 120_000L -> deviceStatus(row.run, DESKTOP, "offline", "Nessun contatto recente con Fedora", at)
                else -> deviceStatus(row.run, DESKTOP, "pending", "In attesa di Fedora", at)
            }
        }
    }
    val permission = "phone:permission"
    if (denied.isEmpty()) recover(permission, at)
    else if ((incident(permission)?.nextTry ?: 0) <= at) {
        val first = denied.first()
        val subject = "Allarme " + first.run.take(12) + " · " + format(first.due, "dd/MM HH:mm") +
            if (denied.size > 1) " (+${denied.size - 1})" else ""
        fail(permission, subject, "Android", "programmazione", "PERMESSO", at)
    }
    reconcileBand(band, at, reconnect)
}

const val GADGETBRIDGE = "nodomain.freeyourgadget.gadgetbridge"
fun Store.reconcileBand(driver: BandDriver, at: Long, reconnect: Boolean) {
    val app = option("bandPackage") ?: GADGETBRIDGE
    val enabled = option("bandEnabled") == "1"
    val address = option("bandAddress").orEmpty()
    val slots = option("slots")?.toIntOrNull()?.coerceIn(0, 32) ?: 0
    val zone = ZoneId.systemDefault()
    val install = checkNotNull(option("installation"))
    val planned = schedule().filter { BAND in it.spec().devices && it.state != "active" && it.due > at }
    val configured = enabled && address.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")) && slots > 0
    val available = configured && driver.available(app)
    val existing = band().associateBy { it.run }
    val decisions = bandWindow(planned.map { BandCandidate(it.run, it.due) }, at, zone, slots)
    val desired = decisions.filter { it.time != null }.mapTo(mutableSetOf()) { it.run }
    val keep = mutableSetOf<String>()
    // Un broadcast inviato mentre il bracciale è offline non è una conferma.
    // Alla riconnessione ripeti solo la rimozione dei titoli che abbiamo realmente creato.
    for (retired in removals()) {
        val isCurrent = existing[retired.run]?.let { it.address == retired.address && it.app == retired.app } == true
        val title = ownedBandTag(install, retired.run, retired.tag)
        if (retired.due <= at || isCurrent || title == null) {
            forgetRemoval(retired.run, retired.address, retired.app)
        } else if (reconnect && driver.available(retired.app)) {
            val result = runCatching { driver.dismiss(retired.original().copy(tag = title)) }
            if (result.isSuccess) save(retired.copy(sent = at))
        }
    }
    for (row in existing.values) {
        val title = ownedBandTag(install, row.run, row.tag) ?: continue
        // Non disattivare un allarme nativo mentre la Band potrebbe ancora vibrare.
        if (at >= row.due && at - row.due < 60 * 60_000L) continue
        val same = row.zone == zone.id && row.address == address && row.app == app
        val close = row.due > at && row.due - at < 75_000 && planned.any { it.run == row.run }
        if (configured && same && (close || row.run in desired && (!reconnect || at - row.sent < 60_000))) {
            keep.add(row.run)
            continue
        }
        val id = "band-remove:" + row.run
        if ((incident(id)?.nextTry ?: 0) > at && !reconnect) continue
        if (driver.available(row.app) && runCatching { driver.dismiss(row.copy(tag = title)) }.isSuccess) {
            forgetBand(row.run)
            if (row.due > at) save(BandRemoval(row.run, row.tag, row.due, row.zone, at, row.address, row.app))
            recover(id, at)
            observe(row.run, "unverified", at, "DISMISS_SENT", BAND)
        } else {
            fail(id, "Allarme " + row.run.take(12), "Band", "cancellazione", "GADGETBRIDGE", at)
        }
    }
    for (decision in decisions) {
        val run = decision.run
        val id = "band-set:$run"
        fun status(state: String, detail: String) = deviceStatus(run, BAND, state, detail, at)
        when {
            !configured -> status("offline", "Configura Gadgetbridge e gli slot")
            run in keep -> status("unverified", "Inviato a Gadgetbridge, senza riscontro")
            decision.time == null -> status(if (decision.issue?.startsWith("In attesa") == true) "pending" else "failed",
                decision.issue ?: "Ora non disponibile")
            !reconnect && (incident(id)?.nextTry ?: 0) > at -> status("failed", "Nuovo tentativo in attesa")
            !available -> {
                status("failed", "Gadgetbridge non disponibile")
                if ((incident(id)?.nextTry ?: 0) <= at) fail(id, "Allarme " + run.take(12), "Band", "programmazione", "GADGETBRIDGE", at)
            }
            band().any { it.run == run } || band().size >= slots -> status("pending", "Cancellazione precedente in sospeso")
            else -> {
                val due = planned.single { it.run == run }.due
                val row = BandRow(run, bandTag(install, run), due, zone.id, at, address, app)
                if (runCatching { driver.set(row, checkNotNull(decision.time)) }.isSuccess) {
                    save(row)
                    forgetRemoval(run, address, app)
                    status("unverified", "Inviato a Gadgetbridge, senza riscontro")
                    observe(run, "unverified", at, "SET_SENT", BAND)
                    recover(id, at)
                } else {
                    status("failed", "Invio non riuscito")
                    fail(id, "Allarme " + run.take(12), "Band", "programmazione", "INVIO", at)
                }
            }
        }
    }
}
