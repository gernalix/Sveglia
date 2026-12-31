package io.github.gernalix.sveglia

import org.json.JSONObject

data class Catalog(
    val events: Map<String, EventRow> = emptyMap(),
    val items: List<Occurrence> = emptyList(),
    val policies: Map<String, Policy> = emptyMap(),
    val rules: List<Rule> = emptyList(),
    val manual: Map<String, Pair<ManualRow, Spec>> = emptyMap(),
) {
    fun plans(item: Occurrence) = planFor(item, policies[item.key], policies[item.masterKey], rules)
    fun plans(): List<Plan> = items.flatMap { plans(it) } + manual.values.filter { it.first.enabled }.map { (row, spec) ->
        Plan(stableId("manual", row.id), row.title, row.due, spec, row.origin)
    }
}

fun Store.snapshotHistory(row: Scheduled, state: String): Past =
    Past.from(row, state).copy(ruleName = row.rule?.let { id -> rules().find { it.id == id }?.name })

fun Store.catalog(): Catalog {
    val events = events().associateBy { it.key }
    val selections = targets().groupBy { it.parent to it.spec }
    val specs = specs().groupBy({ it.parent }) { s ->
        Spec(s.id, s.anchor, s.minutes, selections.getValue(s.parent to s.id).map { it.device },
            s.sound, s.vibrate, s.volume, s.syncStop)
    }
    val conditions = conditions().groupBy({ it.rule }) { Condition(it.field, it.value, it.negate) }
    return Catalog(
        events,
        occurrences().map { it.value(events.getValue(it.key), events[it.master]) },
        policies().associate { it.key to Policy(it.key, it.revision, if (it.inherit) null else specs["policy:" + it.key].orEmpty()) },
        rules().map { Rule(it.id, it.name, it.priority, it.enabled, it.matchAny, it.exclude,
            conditions.getValue(it.id), specs["rule:" + it.id].orEmpty()) },
        manual().associate { it.id to (it to specs.getValue("manual:" + it.id).single()) },
    )
}

fun Store.replaceSpecs(parent: String, list: List<Spec>) {
    clearSpecs(parent)
    list.validated().forEachIndexed { order, s ->
        save(SpecRow(parent, s.id, order, s.anchor, s.minutes, s.sound, s.vibrate, s.volume, s.syncStop))
        s.devices.forEachIndexed { i, d -> save(TargetRow(parent, s.id, d, i)) }
    }
}

fun Store.putRule(rule: Rule) {
    removeRule(rule.id)
    save(RuleRow(rule.id, rule.name, rule.priority, rule.enabled, rule.any, rule.exclude))
    rule.conditions.forEachIndexed { i, c -> save(ConditionRow(rule.id, i, c.field, c.value, c.negate)) }
    replaceSpecs("rule:" + rule.id, rule.alarms)
}

fun Store.putPolicy(value: Policy, state: String, source: String, issue: String? = null) {
    save(PolicyRow(value.key, value.revision, value.alarms == null, state, source, issue))
    replaceSpecs("policy:" + value.key, value.alarms.orEmpty())
}

fun ManualRow.json(spec: Spec): JSONObject = JSONObject().put("title", title).put("at", due)
    .put("origin", origin).put("spec", spec.json())

fun Store.applyConfig(key: String, data: JSONObject?) {
    val id = key.substringAfter(':')
    require(id.matches(Regex("[a-zA-Z0-9._-]{1,80}")))
    when (key.substringBefore(':')) {
        "manual" -> {
            val owner = manual(id)?.owner
            if (data == null) {
                removeManual(id)
                clearSpecs(key)
            } else {
                data.keysOnly("title", "at", "origin", "spec")
                val s = Spec.parse(data.getJSONObject("spec"))
                require(s.id == id && s.anchor == "start" && s.minutes == 0)
                val title = data.str("title")
                require(title.length in 1..300 && data.number("at") in 1..253402300799999L)
                save(ManualRow(id, title, data.number("at"), data.str("origin").take(300), owner))
                replaceSpecs(key, listOf(s))
            }
        }
        "rule" -> {
            if (data == null) {
                removeRule(id)
                clearSpecs(key)
            } else putRule(Rule.parse(data).also { require(it.id == id) })
        }
        "policy" -> {
            if (policy(id)?.source == "calendar") return
            if (data == null) {
                removePolicy(id)
                clearSpecs(key)
            } else putPolicy(Policy.parse(data).also { require(it.key == id) }, "synced", "relay")
        }
        else -> error("Tipo di configurazione non valido")
    }
}

fun Store.relayEnabled() = !option("endpoint").isNullOrBlank() && !option("device").isNullOrBlank()

fun Store.latestPeer(run: String) = latestDesktop(run, option("peerBoundary")?.toLongOrNull() ?: 0L)

/** Rimuove l'associazione locale. Non revoca il dispositivo del server né modifica lo storico. */
internal fun Store.clearPairing() {
    check(!relayEnabled() && schedule().none { it.state == "active" })
    val old = pending().filter { it.kind != "calendar" }.map { it.id }.toSet()
    old.forEach { done(it) }
    incidents().filter { it.id in old || it.id == "relay" || it.id.startsWith("receipt:") }.forEach {
        dropAlert(it.id)
        resolve(it.id)
    }
    clearPeerRevisions()
    clearPeerReceipts()
    clearPeerSettings()
    save(Setting("peerBoundary", lastTracePosition().toString()))
    devices().find { it.id == DESKTOP }?.let { save(it.copy(seen = null)) }
    policies().filter { it.source == "relay" }.forEach { save(it.copy(state = "local", issue = null)) }
}

fun Store.queue(kind: String, key: String, data: JSONObject?, at: Long, id: String = freshId()): String? {
    if (kind != "calendar" && !relayEnabled() && option("paired").isNullOrBlank()) return null
    val previous = if (kind == "config") pending().count { it.kind == "config" && it.key == key } else 0
    val base = if (kind == "config") (head(key)?.revision ?: 0L) + previous else 0L
    save(Pending(id, kind, key, data?.toString() ?: "null", base, at))
    return id
}

fun Store.observe(run: String, state: String, at: Long, error: String? = null, device: String = PHONE) {
    val id = freshId()
    trace(Trace(id, run, device, state, at, error))
    queue("telemetry", run, JSONObject().put("at", at).put("state", state).put("target", device)
        .put("code", error ?: JSONObject.NULL), at, id)
}

fun Store.fail(id: String, subject: String, target: String, action: String, code: String, at: Long): Long {
    val old = incident(id)
    val count = (old?.attempts ?: 0) + 1
    val retry = at + retryDelay(count, option("retry")?.toIntOrNull() ?: 5)
    val alert = count >= (option("threshold")?.toIntOrNull() ?: 3) && option("telegram") == "1"
    if (alert && old?.alerted != true) {
        val impact = when {
            action == "arresto" -> "La sveglia potrebbe suonare ancora. Arrestala sul dispositivo."
            action == "cancellazione" -> "La sveglia precedente potrebbe suonare. Controllala sul dispositivo."
            code == "PERMESSO" -> "Le sveglie esatte sono bloccate. Verifica le autorizzazioni Android."
            target == "Calendar" -> "Gli orari locali potrebbero essere obsoleti. Controlla l’accesso a Calendar."
            else -> "La modifica non è confermata. Verifica il dispositivo e la connessione."
        }
        val message = "Alarms Everywhere · $subject\n$target · $action\nTentativi $count · $code\n$impact"
        save(Alert(id, message, at, 0))
    }
    save(Incident(id, subject, target, action, count, code, retry, alert || old?.alerted == true))
    save(Attempt(operation = id, at = at, number = count, error = code))
    return retry
}

fun Store.recover(id: String, at: Long) {
    val old = incident(id) ?: return
    if (dropAlert(id) == 0 && old.alerted && option("recovery") == "1") {
        save(Alert(freshId(), "Alarms Everywhere · " + old.subject + " · " + old.target + " di nuovo sincronizzato", at, 0))
    }
    resolve(id)
}

fun Store.applyBatch(info: CalRow, batch: Batch, encryptedCursor: String, at: Long) {
    if (batch.complete) clearEvents(info.id)
    fun remote(obj: GoogleObject) {
        val previous = policy(obj.key)
        val parsed = runCatching { obj.metadata() }
        val warning = if (parsed.isFailure) "Metadati Alarms Everywhere non validi" else null
        removeReplaced(info.id, obj.id, obj.key)
        save(EventRow(obj.key, info.id, obj.id, obj.etag, obj.raw, warning))
        if (previous?.state in listOf("pending", "conflict", "local")) return
        val p = parsed.getOrNull()
        when {
            warning != null -> putPolicy(Policy(obj.key, 1, emptyList()), "invalid", "calendar", warning)
            p != null -> putPolicy(p, "synced", "calendar")
            previous?.source == "calendar" -> {
                removePolicy(obj.key)
                clearSpecs("policy:" + obj.key)
            }
        }
    }
    batch.masters.forEach(::remote)
    val changes = batch.changes.associateBy { it.id }.values
    val removed = changes.filter { it.item == null }.map { it.id }.toSet()
    changes.forEach { change ->
        val item = change.item ?: return@forEach
        if (item.series in removed) return@forEach
        remote(requireNotNull(change.google))
        save(OccRow(item.key, item.masterKey, item.original, item.title, item.description, item.place, item.organizer,
            item.start, item.end, item.zone, item.allDay, item.kind))
    }
    removed.forEach { removeEvent(info.id, it) }
    // Una modifica ancora in coda non va mai inviata all'identificativo riciclato di un'altra eccezione.
    val byRemote = changes.mapNotNull { it.item }.associateBy { it.event }
    val deleted = changes.filter { it.item == null && !it.outsideWindow }.map { it.id }.toSet()
    pending().filter { it.kind == "calendar" }.forEach { op ->
        val data = JSONObject(op.data)
        if (data.str("calendar") != info.id) return@forEach
        val id = data.str("remote")
        val current = event(op.key)
        when {
            current != null && current.remote != id -> {
                data.put("remote", current.remote)
                // Mantieni l'ETag di origine per imporre il confronto con le modifiche concorrenti.
                save(op.copy(data = data.toString()))
            }
            current == null && (id in deleted || data.optString("series") in deleted || id in byRemote) -> {
                done(op.id)
                dropAlert(op.id)
                resolve(op.id)
                if (policy(op.key)?.source == "calendar") {
                    removePolicy(op.key)
                    clearSpecs("policy:" + op.key)
                }
            }
        }
    }
    save(info.copy(cursor = encryptedCursor, lastFull = if (batch.complete) at else info.lastFull,
        lastSync = at, error = null))
    recover("calendar:" + info.id, at)
}
