package io.github.gernalix.sveglia

import org.json.JSONArray
import org.json.JSONObject

class SyncEngine(private val repo: Repository) {
    fun connect(token: String) {
        val infos = CalendarAuth.feed(token).calendars()
        repo.change(plan = true) {
            for (info in infos) {
                val current = calendar(info.id)
                save(CalRow(info.id, info.name, info.zone, info.writable, current?.selected == true))
            }
            calendars().filter { c -> infos.none { it.id == c.id } }.forEach {
                clearEvents(it.id)
                save(it.copy(selected = false, cursor = null, error = "Accesso rimosso"))
            }
            save(Setting("google", "1"))
            recover("oauth", now())
        }
        calendars(token)
    }

    fun calendars(token: String? = null, force: Boolean = false) = synchronized(repo.calendarLock) {
        if (repo.read { option("google") != "1" }) return@synchronized
        val at = now()
        if (!force && token == null && repo.read { (incident("oauth")?.nextTry ?: 0) > at }) return@synchronized
        val feed = try {
            CalendarAuth.feed(token ?: CalendarAuth.background(repo.context))
        } catch (e: Exception) {
            repo.change {
                if ((incident("oauth")?.nextTry ?: 0) <= at)
                    fail("oauth", "Eventi selezionati", "Calendar", "autorizzazione", errorCode(e), at)
            }
            return@synchronized
        }
        repo.change { recover("oauth", at) }
        val pending = repo.read { pending().filter { it.kind == "calendar" && it.nextTry <= at } }
        for (op in pending) {
            val data = JSONObject(op.data)
            val key = op.key
            if (repo.read { calendar(data.str("calendar"))?.selected != true }) continue
            try {
                val previous = GoogleObject(data.str("remote"), key, data.str("etag"),
                    if (data.isNull("previous")) null else data.str("previous"))
                val desired = Policy.parse(data.getJSONObject("desired"))
                val result = feed.patch(data.str("calendar"), previous, desired)
                require(result.metadata() == desired)
                repo.change {
                    if (pending(op.id) == null) return@change
                    event(key)?.let { save(it.copy(etag = result.etag, metadata = result.raw, warning = null)) }
                    policy(key)?.let { save(it.copy(state = "synced", issue = null)) }
                    done(op.id)
                    recover(op.id, now())
                }
            } catch (e: Exception) {
                repo.change {
                    if (pending(op.id) == null) return@change
                    val code = errorCode(e)
                    val conflict = e is RemoteFailure && e.code == 412
                    val next = if (conflict) Long.MAX_VALUE else
                        fail(op.id, "Allarme " + key.take(12), "Calendar", "modifica", code, at)
                    save(op.copy(attempts = op.attempts + 1, nextTry = next, error = code))
                    policy(key)?.let { save(it.copy(state = if (conflict) "conflict" else "pending", issue = code)) }
                }
            }
        }
        for (cal in repo.read { calendars().filter { it.selected } }) {
            val id = "calendar:" + cal.id
            if (!force && repo.read { (incident(id)?.nextTry ?: 0) > at }) continue
            try {
                val cursor = cal.cursor?.takeIf { !force && at - cal.lastFull < DAY }
                    ?.let { runCatching { repo.credentials.open(id, it) }.getOrNull() }
                val batch = feed.download(cal.info(), cursor, at)
                val sealed = repo.credentials.seal(id, batch.cursor)
                repo.change(plan = true) {
                    if (calendar(cal.id)?.selected == true) applyBatch(cal, batch, sealed, now())
                }
            } catch (e: Exception) {
                repo.change {
                    val current = calendar(cal.id) ?: return@change
                    save(current.copy(error = errorCode(e)))
                    fail(id, "Eventi del calendario selezionato", "Calendar", "lettura eventi", errorCode(e), at)
                }
            }
        }
    }

    fun relayOnly() = synchronized(repo.networkLock) {
        if (!repo.read { relayEnabled() }) return@synchronized
        repeat(8) {
            if (!exchange(now())) return@synchronized
        }
    }

    private fun exchange(at: Long): Boolean {
        val (address, local, start) = repo.read {
            Triple(checkNotNull(option("endpoint")), checkNotNull(option("device")), option("cursor")?.toLongOrNull() ?: 0)
        }
        val ops = repo.read {
            val keys = mutableSetOf<String>()
            pending().filter { op ->
                op.kind != "calendar" && (op.kind != "config" || keys.add(op.key) && head(op.key)?.conflict == null)
                    && op.nextTry <= at
            }.take(16)
        }
        if (ops.isEmpty() && repo.read { (incident("relay")?.nextTry ?: 0) > at }) return false
        val payload = JSONObject().put("v", 1).put("device", local).put("role", PHONE)
            .put("cursor", start).put("ops", JSONArray(ops.map { it.protocolJson() }))
        val halted = mutableListOf<String>()
        return try {
            val result = fetchJson(validatedEndpoint(address) + "/v1/exchange", "POST", payload, repo.credentials.read(Secret.BACKEND))
            require(result.integer("v") == 1)
            val receipts = result.getJSONArray("results").objects()
            val entries = result.getJSONArray("entries").objects()
            require(receipts.size == ops.size)
            val changes = entries.any { it.str("by") != local }
            if (changes || ops.isNotEmpty() || repo.read {
                    incident("relay") != null || (option("lastRelay")?.toLongOrNull() ?: 0) + 60_000 < at ||
                        awaiting().any { it.sent + 60_000 < at && (incident("receipt:" + it.id)?.nextTry ?: 0) <= at }
                }) {
                repo.change(plan = changes) {
                    require(address == option("endpoint") && local == option("device"))
                    ops.zip(receipts).forEach { (op, r) -> processReceipt(op, r, at) }
                    val peer = result.getJSONArray("presence").objects().firstOrNull { it.str("role") == DESKTOP }
                    devices().find { it.id == DESKTOP }?.let {
                        save(it.copy(seen = if (peer == null || peer.isNull("seen")) null else peer.number("seen")))
                    }
                    var cursor = start
                    for (entry in entries) {
                        require(entry.number("seq") > cursor)
                        cursor = entry.number("seq")
                        received(entry, local, at, halted)
                    }
                    require(cursor == result.number("cursor"))
                    save(Setting("cursor", cursor.toString()))
                    save(Setting("lastRelay", at.toString()))
                    recover("relay", at)
                    for (r in awaiting().filter { it.sent + 60_000 < at }) {
                        val id = "receipt:" + r.id
                        if ((incident(id)?.nextTry ?: 0) <= at)
                            fail(id, "Operazione " + r.key.takeLast(12), "Fedora", "conferma", "NESSUNA_RISPOSTA", at)
                    }
                }
            } else if (result.number("cursor") != start) {
                repo.change { save(Setting("cursor", result.number("cursor").toString())) }
            }
            halted.forEach { repo.clock.cancel(it); RingBus.silence(it) }
            result.flag("more") || ops.size == 16 || changes || (ops.isNotEmpty() && repo.read {
                pending().any { it.kind != "calendar" && it.nextTry <= at && head(it.key)?.conflict == null }
            })
        } catch (e: Exception) {
            repo.change {
                val code = errorCode(e)
                if (ops.isEmpty()) fail("relay", "Comandi remoti", "Fedora", "sincronizzazione", code, at)
                for (op in ops) {
                    if (pending(op.id) == null) continue
                    val operation = when {
                        op.kind == "config" && op.data == "null" -> "cancellazione"
                        op.kind == "config" -> "programmazione o modifica"
                        op.kind == "stop" -> "arresto"
                        else -> op.kind
                    }
                    val next = fail(op.id, "Allarme " + op.key.takeLast(12), "Fedora", operation, code, at)
                    save(op.copy(attempts = op.attempts + 1, nextTry = next, error = code))
                }
            }
            false
        }
    }

    fun telegram() = synchronized(repo.telegramLock) {
        val at = now()
        val alert = repo.read {
            if (option("telegram") != "1" || (option("alertAfter")?.toLongOrNull() ?: 0L) > at) null
            else alerts().firstOrNull { it.nextTry <= at }
        } ?: return@synchronized
        try {
            val token = repo.credentials.read(Secret.BOT)
            val chat = repo.credentials.read(Secret.CHAT)
            val response = fetchJson("https://api.telegram.org/bot$token/sendMessage", "POST",
                JSONObject().put("chat_id", chat).put("text", alert.message).put("protect_content", true))
            require(response.flag("ok"))
            repo.change {
                dropAlert(alert.id)
                save(Setting("alertAfter", (now() + 60000).toString()))
            }
        } catch (_: Exception) {
            repo.change {
                if (alerts().any { it.id == alert.id }) save(alert.copy(nextTry = at + retryDelay(alert.attempts + 1, 30),
                    attempts = alert.attempts + 1))
            }
        }
        Unit
    }
}

internal fun Store.received(entry: JSONObject, local: String, at: Long, halted: MutableList<String>) {
    if (entry.str("by") == local) return
    val kind = entry.str("kind")
    val key = entry.str("key")
    val data = entry.optJSONObject("data")
    val id = entry.str("id")
    val role = entry.str("role")
    require(role in listOf(DESKTOP, PHONE))
    if (role != PHONE && kind in listOf("stop", "config")) {
        queue("ack", id, JSONObject().put("state", "received").put("at", at), at)
    }
    var applied = true
    when (kind) {
        "stop" -> {
            require(key.matches(Regex("[0-9a-f]{64}")))
            if (role == PHONE && data?.optBoolean("direct") == true) return
            applied = halt(key, role, checkNotNull(data).number("at"), at, fromPeer = true)
            if (applied) halted.add(key)
        }
        "telemetry" -> {
            require(data != null && key.matches(Regex("[0-9a-f]{64}")))
            val target = data.str("target")
            val state = data.str("state")
            val bandTrace = role == PHONE && target == BAND && state in setOf("unverified", "failed")
            require(target == role || bandTrace)
            require(state in setOf("received", "scheduled", "unverified", "fired", "stopped", "missed", "failed", "cancelled"))
            val code = if (data.isNull("code")) null else data.str("code").also {
                require(it.matches(Regex("[A-Za-z0-9._-]{1,80}")))
            }
            val timestamp = data.number("at")
            trace(Trace(id, key, target, state, timestamp, code))
            if (bandTrace) return
            if (state == "scheduled") recover("schedule:$key", at)
            val old = past(key)
            if (old != null && old.started == null && state in listOf("fired", "stopped", "missed", "failed")) {
                save(old.copy(outcome = state, error = code ?: old.error))
            }
        }
        "ack" -> {
            val receipt = receipt(key) ?: return
            val state = checkNotNull(data).str("state")
            require(state in listOf("received", "applied", "failed"))
            if (receipt.state in listOf("applied", "failed")) return
            save(receipt.copy(state = state, at = data.number("at")))
            if (state == "applied") recover("receipt:$key", at)
            if (state == "failed") fail("receipt:$key", "Operazione " + receipt.key.takeLast(12),
                "Fedora", "applicazione", "RIFIUTATA", at)
        }
        "config" -> {
            val rev = entry.number("rev")
            val previous = head(key)
            if (rev > (previous?.revision ?: 0)) {
                val pending = pending().lastOrNull { it.kind == "config" && it.key == key }
                if (pending != null) {
                    val conflict = JSONObject().put("local", pending.jsonData()).put("remote", data ?: JSONObject.NULL)
                    save(Head(key, rev, conflict.toString()))
                    applied = false
                } else {
                    applyConfig(key, data)
                    save(Head(key, rev))
                }
            }
        }
        else -> error("Operazione non valida")
    }
    if (role != PHONE && kind in listOf("stop", "config"))
        queue("ack", id, JSONObject().put("state", if (applied) "applied" else "failed").put("at", at), at)
}

internal fun Store.processReceipt(op: Pending, receipt: JSONObject, at: Long) {
    require(op.id == receipt.str("id"))
    if (pending(op.id) == null) return
    if (receipt.str("status") == "conflict") {
        val local = pending().lastOrNull { it.key == op.key && it.kind == "config" } ?: op
        val conflict = JSONObject().put("local", local.jsonData()).put("remote", receipt.get("current"))
        save(Head(op.key, receipt.number("rev"), conflict.toString()))
        save(op.copy(nextTry = Long.MAX_VALUE, error = "CONFLITTO"))
        return
    }
    require(receipt.str("status") == "applied")
    if (op.kind == "config") {
        save(Head(op.key, receipt.number("rev")))
        if (op.key.startsWith("policy:")) policy(op.key.substringAfter(':'))?.let {
            save(it.copy(state = "synced", issue = null))
        }
    }
    if (op.kind == "config" || op.kind == "stop") save(Receipt(op.id, op.key, "sent", at, at))
    done(op.id)
    recover(op.id, at)
}

private fun Pending.jsonData(): Any = if (data == "null") JSONObject.NULL else JSONObject(data)
private fun Pending.protocolJson(): JSONObject = JSONObject().put("id", id).put("kind", kind).put("key", key)
    .put("base", base).put("data", jsonData())
