package io.github.gernalix.sveglia

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.util.concurrent.Callable

data class Snapshot(
    val catalog: Catalog = Catalog(), val calendars: List<CalRow> = emptyList(),
    val agenda: List<Scheduled> = emptyList(), val devices: List<DeviceRow> = emptyList(),
    val states: List<Programming> = emptyList(), val history: List<Past> = emptyList(),
    val traces: List<Trace> = emptyList(), val settings: Map<String, String> = emptyMap(),
    val problems: List<Incident> = emptyList(), val policies: List<PolicyRow> = emptyList(),
    val conflicts: List<Head> = emptyList(), val grants: List<AppGrant> = emptyList(),
    val pending: Int = 0, val installed: String? = null, val secrets: Set<Secret> = emptySet(),
) {
    fun name(device: String) = devices.find { it.id == device }?.name ?: device
    fun state(run: String, device: String) = states.find { it.run == run && it.device == device }
}

class Repository private constructor(val context: Context) {
    val db = PhoneDb.open(context)
    val store = db.store()
    val clock = AndroidClock(context)
    val band = Gadgetbridge(context)
    val journal = DirectJournal(context)
    val credentials = Credentials(context)
    val changes = MutableStateFlow(0L)
    val networkLock = Any()
    val telegramLock = Any()
    val calendarLock = Any()
    private var ready = false

    companion object {
        @Volatile private var instance: Repository? = null
        fun get(context: Context): Repository = instance ?: synchronized(this) {
            instance ?: Repository(context.applicationContext).also { instance = it }
        }
    }

    @Synchronized fun <T> read(action: Store.() -> T): T {
        if (!ready) {
            db.runInTransaction(Runnable {
                if (store.option("installation") == null) {
                    store.save(Setting("installation", freshId()))
                    store.save(DeviceRow(PHONE, "Questo telefono"))
                    store.save(DeviceRow(DESKTOP, "Fedora"))
                    store.save(DeviceRow(BAND, "Mi Band"))
                }
            })
            ready = true
        }
        return store.action()
    }

    @Synchronized fun <T> change(
        plan: Boolean = false, force: Boolean = false, reconnect: Boolean = false,
        send: Boolean = false, action: Store.() -> T,
    ): T = read {
        val result = db.runInTransaction(Callable {
            val value = action.invoke(this)
            if (plan) reconcile(clock, band, now(), force, reconnect)
            value
        })
        changes.value++
        if (send && (pending().isNotEmpty() || alerts().isNotEmpty() || incidents().isNotEmpty())) Work.send(context)
        result
    }

    fun snapshot() = read {
        Snapshot(catalog(), calendars(), schedule(), devices(), programming(), history(), traces(),
            settings().associate { it.name to it.value }, incidents(), policies(), conflicts(), grants(), pending().size,
            band.version(), Secret.entries.filter { credentials.has(it) }.toSet())
    }

    fun manual(row: ManualRow, spec: Spec) = change(plan = true, send = true) {
        require(row.id == spec.id && row.title.isNotBlank() && row.title.length <= 300 && row.due >= now() - 3000)
        require(spec.minutes == 0 && spec.anchor == "start")
        require(pastAlarm(stableId("manual", row.id)) == null)
        val old = manual(row.id)
        require(old == null || old.owner == row.owner)
        val wasShared = old != null && DESKTOP in catalog().manual.getValue(row.id).second.devices
        save(row)
        replaceSpecs("manual:" + row.id, listOf(spec))
        if (DESKTOP in spec.devices || wasShared)
            queue("config", "manual:" + row.id, if (row.enabled && DESKTOP in spec.devices) row.json(spec) else null, now())
        Unit
    }

    fun disableManual(id: String) = change(plan = true, send = true) {
        val (row, spec) = checkNotNull(catalog().manual[id])
        require(row.enabled && row.due > now() && pastAlarm(stableId("manual", id)) == null)
        save(row.copy(enabled = false))
        if (DESKTOP in spec.devices) queue("config", "manual:$id", null, now())
        Unit
    }

    fun deleteManual(id: String) = change(plan = true, send = true) {
        val existing = catalog().manual[id] ?: return@change
        require(schedule().none { it.alarm == stableId("manual", id) && it.state == "active" })
        removeManual(id)
        clearSpecs("manual:$id")
        if (DESKTOP in existing.second.devices) queue("config", "manual:$id", null, now())
        Unit
    }

    fun saveRule(rule: Rule) = change(plan = true, send = true) {
        putRule(rule)
        queue("config", "rule:" + rule.id, rule.json(), now())
        Unit
    }
    fun deleteRule(id: String) = change(plan = true, send = true) {
        removeRule(id)
        clearSpecs("rule:$id")
        queue("config", "rule:$id", null, now())
        Unit
    }

    fun chooseCalendar(id: String, selected: Boolean) = change(plan = true, send = true) {
        val row = checkNotNull(calendar(id))
        save(row.copy(selected = selected, cursor = null, lastFull = 0, error = null))
        if (!selected) clearEvents(id)
        Unit
    }

    fun customize(key: String, specs: List<Spec>?) = change(plan = true, send = true) {
        val event = checkNotNull(event(key))
        val cal = checkNotNull(calendar(event.calendar))
        val current = policy(key)
        val value = Policy(key, (current?.revision ?: 0L) + 1L, specs)
        val fits = runCatching { value.forCalendar() }.isSuccess
        require(!cal.writable || fits)
        if (cal.writable) {
            val old = pending().filter { it.kind == "calendar" && it.key == key }
            val first = old.firstOrNull()?.let { JSONObject(it.data) }
            old.forEach { done(it.id); recover(it.id, now()) }
            val data = JSONObject().put("calendar", cal.id).put("remote", event.remote)
                .put("etag", first?.str("etag") ?: event.etag)
                .put("previous", if (first != null) first.get("previous") else event.metadata ?: JSONObject.NULL)
                .put("desired", value.json())
            occurrences().find { it.key == key }?.master?.let { master -> event(master)?.let { data.put("series", it.remote) } }
            putPolicy(value, "pending", "calendar")
            queue("calendar", key, data, now())
        } else {
            putPolicy(value, if (relayEnabled()) "pending" else "local", "relay")
            queue("config", "policy:$key", value.json(), now())
        }
        Unit
    }

    fun resolveCalendar(key: String, keepLocal: Boolean) = change(plan = true, send = true) {
        val event = checkNotNull(event(key))
        val local = checkNotNull(catalog().policies[key])
        val remote = event.google().metadata()
        pending().filter { it.kind == "calendar" && it.key == key }.forEach { done(it.id); recover(it.id, now()) }
        if (keepLocal) {
            val next = local.copy(revision = maxOf(remote?.revision ?: 0, local.revision) + 1)
            putPolicy(next, "pending", "calendar")
            queue("calendar", key, JSONObject().put("calendar", event.calendar).put("remote", event.remote)
                .put("etag", event.etag).put("previous", event.metadata ?: JSONObject.NULL).put("desired", next.json()), now())
        } else if (remote != null) putPolicy(remote, "synced", "calendar")
        else { removePolicy(key); clearSpecs("policy:$key") }
        Unit
    }

    fun resolveRelay(key: String, keepLocal: Boolean) = change(plan = true, send = true) {
        val h = checkNotNull(head(key))
        val conflict = JSONObject(checkNotNull(h.conflict))
        pending().filter { it.kind == "config" && it.key == key }.forEach { done(it.id); recover(it.id, now()) }
        save(h.copy(conflict = null))
        if (keepLocal) queue("config", key, conflict.optJSONObject("local"), now())
        else applyConfig(key, conflict.optJSONObject("remote"))
        Unit
    }

    fun detachPeer() = synchronized(networkLock) {
        change(plan = true) {
            clearPairing()
            credentials.remove(Secret.BACKEND)
        }
    }

    fun publishSettings() = change(send = true) {
        val all = catalog()
        val pendingKeys = pending().filter { it.kind == "config" }.map { it.key }.toSet()
        fun share(key: String, data: JSONObject) {
            if (key !in pendingKeys && head(key)?.conflict == null) queue("config", key, data, now())
        }
        all.rules.forEach { share("rule:" + it.id, it.json()) }
        all.manual.values.filter { it.first.enabled && DESKTOP in it.second.devices && it.first.due > now() }
            .forEach { (r, s) -> share("manual:" + r.id, r.json(s)) }
        policies().filter { it.source == "relay" }.forEach { p ->
            share("policy:" + p.key, all.policies.getValue(p.key).json())
        }
    }

    @Synchronized fun syncJournal(force: Boolean = false, reconnect: Boolean = false) {
        val entries = journal.all()
        val cleanup = mutableListOf<String>()
        change(plan = true, force = force, reconnect = reconnect) {
            for (record in entries) {
                val row = schedule(record.run)
                if (row == null) { cleanup += record.run; continue }
                if (record.started != 0L) {
                    recordAudio(row, record)
                } else if (record.error != null) {
                    save(snapshotHistory(row, "missed").copy(error = record.error))
                    observe(row.run, "missed", now(), record.error)
                    unschedule(row.run)
                    cleanup += row.run
                }
                if (record.stopped != 0L) {
                    halt(row.run, PHONE, record.stopped, record.stopped)
                    cleanup += row.run
                }
            }
        }
        cleanup.forEach(journal::remove)
    }
    fun stopDesktop(run: String) = change(send = true) {
        require(relayEnabled() && latestPeer(run)?.state == "fired")
        val at = now()
        queue("stop", run, JSONObject().put("at", at).put("direct", true), at)
        past(run)?.let { save(it.copy(requestedBy = PHONE, requested = at)) }
        Unit
    }

    fun stop(run: String, by: String = PHONE, requested: Long = now()) {
        change(send = true) { halt(run, by, requested, now()) }
        journal.remove(run)
        RingBus.silence(run)
    }
}

/** Il servizio può partire con la sola vibrazione. La traccia fired richiede un player avviato. */
internal fun Store.recordAudio(row: Scheduled, entry: RingItem) {
    val old = past(row.run)
    if (old?.stopped != null) return
    val current = old ?: snapshotHistory(row, "failed")
    val first = current.started ?: entry.played.takeIf { it > 0L }
    val damaged = entry.error == "AUDIO"
    val updated = current.copy(started = first, outcome = if (first == null || damaged) "failed" else "fired",
        error = when {
            damaged -> "AUDIO"
            entry.failure > 0L -> "AUDIO_RIPRISTINATO"
            else -> null
        })
    if (old != updated) save(updated)
    if (row.state != "active") save(row.copy(state = "active"))
    if (entry.failure > 0L && old?.error != "AUDIO" && (damaged || old?.error != "AUDIO_RIPRISTINATO"))
        observe(row.run, "failed", entry.failure, "AUDIO")
    if (first != null && old?.started == null) observe(row.run, "fired", first)
    else if (!damaged && old?.error == "AUDIO" && entry.played > entry.failure)
        observe(row.run, "fired", entry.played)
}

fun Store.halt(run: String, by: String, requested: Long, at: Long, fromPeer: Boolean = by != PHONE): Boolean {
    val row = schedule(run)
    if (fromPeer && row?.spec()?.syncStop == false) return false
    val previous = past(run)
    if (!fromPeer && row?.state != "active" && previous?.started == null) return false
    if (mark(StopRow(run, by, requested)) < 0) return true
    if (previous != null) {
        save(previous.copy(outcome = if (previous.started != null) "stopped" else previous.outcome,
            stopped = if (previous.started != null || row?.state == "active") at else previous.stopped, requestedBy = by, requested = requested))
    } else if (row != null) {
        val observed = traces(run).filter { it.device == by }.map { it.state }
        val result = when { "stopped" in observed -> "stopped"; "fired" in observed -> "fired"; else -> "cancelled" }
        save(snapshotHistory(row, result).copy(requestedBy = by, requested = requested))
    }
    if (row != null) {
        unschedule(run)
        if (row.state == "active") observe(run, "stopped", at)
        if (!fromPeer && row.spec().syncStop && DESKTOP in row.spec().devices)
            queue("stop", run, JSONObject().put("at", requested), at)
    }
    return true
}
