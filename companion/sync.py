"""Trasporto asincrono rispetto al loop audio. Le code sopravvivono ai riavvii."""
import json
import threading
import time
from contextlib import closing

from . import oauth, vault
from .google import Calendar, Feed
from .identity import retry_delay, stable_id
from .model import DAY, require
from .net import RemoteError, endpoint, request
from .protocol import check_op
from .storage import (
    apply_batch,
    apply_config,
    now_ms,
    open_db,
    queue,
    replan,
    set_option,
    setting,
    stop,
)


def error_code(error):
    return f"HTTP-{error.code}" if isinstance(error, RemoteError) else (
        "FORMATO" if isinstance(error, (ValueError, KeyError, TypeError)) else "INDISPONIBILE")


def wait_until(db, key):
    row = db.execute("SELECT next_try FROM failures WHERE id=?", (key,)).fetchone()
    return row[0] if row else 0


def failed(db, key, subject, target, operation, code, at):
    previous = db.execute("SELECT count,alerted FROM failures WHERE id=?", (key,)).fetchone()
    count, sent = (previous[0] + 1, previous[1]) if previous else (1, 0)
    delay = retry_delay(count, int(setting(db, "retry", "5")))
    retry = at + (min(30000, delay) if key.startswith("audio:") else delay)
    db.execute("INSERT INTO attempts(operation,attempt,at,code) VALUES(?,?,?,?)", (key, count, at, code))
    if (count >= int(setting(db, "threshold", "3")) and not sent
            and setting(db, "telegram") == "1"):
        impact = {
            "riproduzione": "Allarme attivo senza audio confermato. Controlla l'uscita e PipeWire.",
            "stop": "La sveglia potrebbe suonare ancora. Controlla il telefono.",
            "riconciliazione Calendar": "Orari locali forse obsoleti. Controlla accesso a Calendar e rete.",
            "ricezione arresti e modifiche": "Arresti e modifiche in ritardo. Controlla relay e rete.",
        }.get(operation, "Modifica non confermata. Controlla il dispositivo e la connessione.")
        message = (f"Alarms Everywhere · {subject}\n{target} · {operation}\n"
                   f"Tentativi {count} · {code}\n{impact}")
        db.execute("INSERT OR IGNORE INTO alerts(id,message) VALUES(?,?)", (key, message))
        sent = 1
    db.execute("INSERT OR REPLACE INTO failures VALUES(?,?,?,?,?,?,?,?)",
               (key, subject, target, operation, count, code, retry, sent))
    return retry


def recovered(db, key, at):
    previous = db.execute("SELECT * FROM failures WHERE id=?", (key,)).fetchone()
    if not previous:
        return
    pending = db.execute("DELETE FROM alerts WHERE id=?", (key,)).rowcount
    if not pending and previous["alerted"] and setting(db, "recovery") == "1":
        db.execute("INSERT OR IGNORE INTO alerts(id,message) VALUES(?,?)",
                   (f"ok-{key}-{at}", f"Alarms Everywhere · {previous['subject']} · {previous['target']} · "
                    + ("riproduzione ripristinata" if key.startswith("audio:") else "sincronizzazione ripristinata")))
    db.execute("DELETE FROM failures WHERE id=?", (key,))


def send_alert(db, at, post=request):
    if setting(db, "telegram") != "1" or int(setting(db, "alert_after", "0")) > at:
        return
    row = db.execute("SELECT * FROM alerts WHERE next_try<=? ORDER BY rowid LIMIT 1", (at,)).fetchone()
    if not row:
        return
    try:
        result = post("https://api.telegram.org/bot" + vault.get("bot_token") + "/sendMessage", "POST",
                      body={"chat_id": vault.get("chat_id"), "text": row["message"], "protect_content": True})
        require(result.get("ok") is True)
    except Exception:
        with db:
            db.execute("UPDATE alerts SET tries=tries+1,next_try=? WHERE id=?",
                       (at + retry_delay(row["tries"] + 1, 30), row["id"]))
    else:
        with db:
            db.execute("DELETE FROM alerts WHERE id=?", (row["id"],))
            set_option(db, "alert_after", at + 60000)


def alert_loop(path, exiting: threading.Event):
    """Un invio lento non deve rallentare né gli arresti remoti né il ciclo audio."""
    with closing(open_db(path)) as db:
        while not exiting.is_set():
            try:
                send_alert(db, now_ms())
            except Exception:
                db.rollback()
            exiting.wait(1)


def pull_calendar(db, info, feed, at):
    row = db.execute("SELECT cursor,last_full FROM calendars WHERE id=?", (info.id,)).fetchone()
    if not row:
        return
    cursor_name = "cursor-" + stable_id("calendar", info.id)
    token = None
    if row["cursor"] and at - row["last_full"] < DAY:
        try:
            candidate = vault.get(cursor_name)
            if stable_id("cursor", candidate) == row["cursor"]:
                token = candidate
        except RuntimeError:
            pass
    batch = feed.download(info, token, at)
    # Se si interrompe la transazione, un digest diverso forza una lettura completa.
    vault.put(cursor_name, batch.cursor)
    with db:
        db.execute("BEGIN IMMEDIATE")
        if not db.execute("SELECT 1 FROM calendars WHERE id=?", (info.id,)).fetchone():
            return
        apply_batch(db, info, batch, at)
        replan(db, at)
        recovered(db, "google:" + info.id, at)


def sync_calendars(db, at):
    feed = None
    for row in list(db.execute("SELECT * FROM calendars")):
        key = "google:" + row["id"]
        if wait_until(db, key) > at:
            continue
        try:
            if feed is None:
                feed = Feed(oauth.access())
            info = Calendar(row["id"], row["name"], row["zone"], bool(row["writable"]))
            pull_calendar(db, info, feed, at)
        except Exception as error:
            with db:
                failed(db, key, "Eventi del calendario selezionato", "Fedora", "riconciliazione Calendar",
                       error_code(error), at)


def apply_entry(db, entry, local, at):
    if entry["by"] == local:
        return
    kind, key, data, role = entry["kind"], entry["key"], entry["data"], entry["role"]
    require(role in ("android", "fedora"))
    check_op(dict(kind=kind, id=entry["id"], key=key, base=0, data=data), role)
    if kind in ("config", "stop"):
        queue(db, "ack", entry["id"], {"at": at, "state": "received"}, at)
        if kind == "config":
            apply_config(db, key, entry["rev"], data)
            applied = True
        else:
            applied = stop(db, key, role, at, requested=data["at"], direct=data.get("direct", False))
        queue(db, "ack", entry["id"], {"at": at, "state": "applied" if applied else "failed"}, at)
    elif kind == "telemetry":
        db.execute("INSERT OR IGNORE INTO telemetry VALUES(?,?,?,?,?,?)",
                   (entry["id"], key, data["target"], data["state"], data["at"], data["code"]))
    elif kind == "ack":
        db.execute("INSERT OR IGNORE INTO receipts VALUES(?,?,?)", (key, data["state"], data["at"]))


def exchange(db, at, post=request):
    address = setting(db, "endpoint")
    device = setting(db, "device")
    if not address or not device:
        return False
    rows = list(db.execute("SELECT * FROM outbox WHERE next_try<=? ORDER BY kind='stop' DESC,created,rowid LIMIT 16", (at,)))
    if not rows and wait_until(db, "relay") > at:
        return False
    cursor = int(setting(db, "cursor", "0"))
    ops = [dict(id=r["id"], key=r["key"], kind=r["kind"], base=r["base"], data=json.loads(r["data"])) for r in rows]
    body = dict(v=1, device=device, role="fedora", cursor=cursor, ops=ops)
    try:
        result = post(endpoint(address) + "/v1/exchange", "POST", token=vault.get("device_token"),
                      body=body, timeout=7)
        require(result["v"] == 1 and len(result["results"]) == len(rows))
        with db:
            db.execute("BEGIN IMMEDIATE")
            require(int(setting(db, "cursor", "0")) == cursor and setting(db, "endpoint") == address)
            for row, receipt in zip(rows, result["results"], strict=True):
                require(receipt["id"] == row["id"] and receipt["status"] == "applied")
                db.execute("DELETE FROM outbox WHERE id=?", (row["id"],))
                recovered(db, row["id"], at)
            for peer in result["presence"]:
                db.execute("UPDATE devices SET last_seen=? WHERE id=?", (peer["seen"], peer["role"]))
            changed = False
            for entry in result["entries"]:
                require(entry["seq"] > cursor)
                cursor = entry["seq"]
                apply_entry(db, entry, device, at)
                changed |= entry["kind"] == "config"
            require(cursor == result["cursor"])
            if changed:
                replan(db, at)
            set_option(db, "cursor", cursor)
            set_option(db, "relay_last", at)
            recovered(db, "relay", at)
        return bool(result["more"] or len(rows) == 16 or changed)
    except Exception as error:
        with db:
            code = error_code(error)
            if not rows:
                failed(db, "relay", "Comandi remoti", "Fedora", "ricezione arresti e modifiche", code, at)
            for row in rows:
                retry = failed(db, row["id"], "Allarme " + row["key"][:12], "Android", row["kind"], code, at)
                db.execute("UPDATE outbox SET attempt=attempt+1,next_try=? WHERE id=?", (retry, row["id"]))
        return False


def network_loop(path, exiting: threading.Event, calendar=False):
    with closing(open_db(path)) as db:
        next_check = 0
        while not exiting.is_set():
            at = now_ms()
            try:
                if calendar:
                    if at >= next_check:
                        sync_calendars(db, at)
                        next_check = at + int(setting(db, "poll", "300")) * 1000
                else:
                    active = db.execute("SELECT 1 FROM schedule WHERE state='active'").fetchone()
                    urgent = setting(db, "endpoint") and db.execute(
                        "SELECT 1 FROM outbox WHERE next_try<=? LIMIT 1", (at,)).fetchone()
                    if (at >= next_check or urgent or (active and next_check > at + 2000)):
                        more = exchange(db, at)
                        next_check = at if more else at + (2000 if active else 15000)
            except Exception:
                # Non includere nel journal eccezioni contenenti risposte o credenziali.
                db.rollback()
                next_check = at + 30000
                time.sleep(1)
            exiting.wait(1 if calendar else 0.5)
