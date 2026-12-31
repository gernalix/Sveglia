"""Stato privato XDG. Una transazione per ogni cambiamento di dominio."""
import json
import os
import sqlite3
import time
import uuid
from contextlib import closing
from pathlib import Path

from .google import metadata
from .identity import stable_id
from .model import GRACE, Occurrence, Plan, plan_for, require
from .protocol import check_config, encode

V1 = """
CREATE TABLE settings(name TEXT PRIMARY KEY,value TEXT NOT NULL);
CREATE TABLE calendars(id TEXT PRIMARY KEY,name TEXT NOT NULL,zone TEXT NOT NULL,
 writable INTEGER NOT NULL,cursor TEXT,last_full INTEGER NOT NULL DEFAULT 0);
CREATE TABLE events(key TEXT PRIMARY KEY,calendar TEXT NOT NULL REFERENCES calendars(id) ON DELETE CASCADE,
 remote TEXT NOT NULL,etag TEXT NOT NULL,UNIQUE(calendar,remote));
CREATE TABLE occurrences(key TEXT PRIMARY KEY REFERENCES events(key) ON DELETE CASCADE,
 master TEXT REFERENCES events(key) ON DELETE CASCADE,original TEXT,title TEXT NOT NULL,
 description TEXT NOT NULL,place TEXT NOT NULL,organizer TEXT NOT NULL,start INTEGER NOT NULL,
 end INTEGER NOT NULL,zone TEXT NOT NULL,all_day INTEGER NOT NULL,kind TEXT NOT NULL);
CREATE INDEX instances ON occurrences(master);
CREATE TABLE policies(key TEXT NOT NULL,source TEXT NOT NULL,rev INTEGER NOT NULL,
 inherit INTEGER NOT NULL,PRIMARY KEY(key,source));
CREATE TABLE rules(id TEXT PRIMARY KEY,name TEXT NOT NULL,priority INTEGER NOT NULL,enabled INTEGER NOT NULL,
 match_any INTEGER NOT NULL,exclude INTEGER NOT NULL);
CREATE TABLE conditions(rule TEXT NOT NULL REFERENCES rules(id) ON DELETE CASCADE,
 position INTEGER NOT NULL,field TEXT NOT NULL,value TEXT NOT NULL,negate INTEGER NOT NULL,
 PRIMARY KEY(rule,position));
CREATE TABLE manual(id TEXT PRIMARY KEY,title TEXT NOT NULL,due INTEGER NOT NULL,origin TEXT NOT NULL);
CREATE TABLE specs(owner TEXT NOT NULL,id TEXT NOT NULL,anchor TEXT NOT NULL,minutes INTEGER NOT NULL,
 sound TEXT NOT NULL,vibrate INTEGER NOT NULL,volume INTEGER NOT NULL,sync_stop INTEGER NOT NULL,
 PRIMARY KEY(owner,id));
CREATE TABLE devices(id TEXT PRIMARY KEY,last_seen INTEGER);
INSERT INTO devices(id) VALUES('android'),('fedora'),('band');
CREATE TABLE targets(owner TEXT NOT NULL,spec TEXT NOT NULL,device TEXT NOT NULL REFERENCES devices(id),
 PRIMARY KEY(owner,spec,device),FOREIGN KEY(owner,spec) REFERENCES specs(owner,id) ON DELETE CASCADE);
CREATE TABLE schedule(run TEXT PRIMARY KEY,alarm TEXT NOT NULL,title TEXT NOT NULL,due INTEGER NOT NULL,
 spec TEXT NOT NULL,origin TEXT NOT NULL,occurrence TEXT,rule TEXT,state TEXT NOT NULL);
CREATE INDEX alarm_due ON schedule(state,due);
CREATE TABLE history(run TEXT PRIMARY KEY,alarm TEXT NOT NULL,title TEXT NOT NULL,due INTEGER NOT NULL,
 origin TEXT NOT NULL,occurrence TEXT,rule TEXT,started INTEGER,stopped INTEGER,requested_by TEXT,
 outcome TEXT NOT NULL,error TEXT);
CREATE INDEX past_alarm ON history(alarm);
CREATE TABLE telemetry(id TEXT PRIMARY KEY,run TEXT NOT NULL,device TEXT NOT NULL REFERENCES devices(id),
 state TEXT NOT NULL,at INTEGER NOT NULL,code TEXT);
CREATE TABLE stops(run TEXT PRIMARY KEY,requested INTEGER NOT NULL,requested_by TEXT NOT NULL);
CREATE TABLE sync_heads(key TEXT PRIMARY KEY,rev INTEGER NOT NULL);
CREATE TABLE outbox(id TEXT PRIMARY KEY,kind TEXT NOT NULL,key TEXT NOT NULL,base INTEGER NOT NULL,
 data TEXT NOT NULL,created INTEGER NOT NULL,attempt INTEGER NOT NULL DEFAULT 0,next_try INTEGER NOT NULL DEFAULT 0);
CREATE TABLE receipts(id TEXT NOT NULL,state TEXT NOT NULL,at INTEGER NOT NULL,PRIMARY KEY(id,state));
CREATE TABLE attempts(id INTEGER PRIMARY KEY,operation TEXT NOT NULL,attempt INTEGER NOT NULL,
 at INTEGER NOT NULL,code TEXT NOT NULL);
CREATE TABLE audio_snapshot(sink TEXT PRIMARY KEY,channels TEXT NOT NULL,muted INTEGER NOT NULL);
PRAGMA user_version=1;
"""
V2 = """
CREATE TABLE failures(id TEXT PRIMARY KEY,subject TEXT NOT NULL,target TEXT NOT NULL,
 operation TEXT NOT NULL,count INTEGER NOT NULL,code TEXT NOT NULL,next_try INTEGER NOT NULL,alerted INTEGER NOT NULL);
CREATE TABLE alerts(id TEXT PRIMARY KEY,message TEXT NOT NULL,next_try INTEGER NOT NULL DEFAULT 0,tries INTEGER NOT NULL DEFAULT 0);
CREATE INDEX pending ON outbox(next_try,created);
PRAGMA user_version=2;
"""


def now_ms():
    return time.time_ns() // 1_000_000


def location():
    return Path(os.environ.get("XDG_DATA_HOME") or Path.home() / ".local/share") / "sveglia"


def open_db(path=None):
    path = Path(path or location() / "sveglia.sqlite")
    path.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
    require(not path.is_symlink() and path.parent.stat().st_mode & 0o077 == 0)
    fd = os.open(path, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    os.close(fd)
    os.chmod(path, 0o600)
    db = sqlite3.connect(path, timeout=10)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    db.execute("PRAGMA busy_timeout=10000")
    version = db.execute("PRAGMA user_version").fetchone()[0]
    require(version in (0, 1, 2))
    if version == 1:
        backup = path.with_name(path.name + ".v1.backup")
        if not backup.exists():
            with closing(sqlite3.connect(backup)) as copy:
                os.chmod(backup, 0o600)
                db.backup(copy)
                require(copy.execute("PRAGMA quick_check").fetchone()[0] == "ok")
    if version < 2:
        try:
            db.executescript("BEGIN IMMEDIATE;" + (V1 if version == 0 else "") + V2)
            require(db.execute("PRAGMA quick_check").fetchone()[0] == "ok")
            require(not db.execute("PRAGMA foreign_key_check").fetchone())
            db.commit()
        except Exception:
            db.rollback()
            db.close()
            raise
    db.execute("PRAGMA journal_mode=WAL")
    db.execute("PRAGMA synchronous=FULL")
    return db


def setting(db, name, default=""):
    row = db.execute("SELECT value FROM settings WHERE name=?", (name,)).fetchone()
    return row[0] if row else default


def set_option(db, name, value):
    db.execute("INSERT INTO settings VALUES(?,?) ON CONFLICT(name) DO UPDATE SET value=excluded.value",
               (name, str(value)))


def queue(db, kind, key, data, at, base=0):
    if not (setting(db, "endpoint") or setting(db, "paired_endpoint")):
        return None
    oid = str(uuid.uuid4())
    db.execute("INSERT INTO outbox(id,kind,key,base,data,created) VALUES(?,?,?,?,?,?)",
               (oid, kind, key, base, encode(data), at))
    return oid


def observe(db, run, state, at, code=None):
    data = dict(at=at, state=state, target="fedora", code=code)
    oid = queue(db, "telemetry", run, data, at)
    db.execute("INSERT INTO telemetry VALUES(?,?,?,?,?,?)",
               (oid or str(uuid.uuid4()), run, "fedora", state, at, code))


def replace_specs(db, owner, settings):
    db.execute("DELETE FROM specs WHERE owner=?", (owner,))
    for spec in settings or []:
        db.execute("INSERT INTO specs VALUES(?,?,?,?,?,?,?,?)", (
            owner, spec["id"], spec["a"], spec["m"], spec["s"], spec["v"], spec["p"], spec["x"]))
        db.executemany("INSERT INTO targets VALUES(?,?,?)",
                       [(owner, spec["id"], target) for target in spec["d"]])


def settings_for(db, owner):
    return [dict(id=r["id"], a=r["anchor"], m=r["minutes"], s=r["sound"], v=bool(r["vibrate"]),
                 p=r["volume"], x=bool(r["sync_stop"]),
                 d=[d[0] for d in db.execute("SELECT device FROM targets WHERE owner=? AND spec=? ORDER BY rowid",
                                             (owner, r["id"]))])
            for r in db.execute("SELECT * FROM specs WHERE owner=? ORDER BY rowid", (owner,))]


def save_policy(db, key, source, value):
    db.execute("DELETE FROM policies WHERE key=? AND source=?", (key, source))
    if value:
        db.execute("INSERT INTO policies VALUES(?,?,?,?)", (key, source, value["rev"], value["alarms"] is None))
    replace_specs(db, f"{source}:{key}", value and value["alarms"])


def read_policy(db, key):
    if not key:
        return None
    row = db.execute("SELECT * FROM policies WHERE key=? ORDER BY source='calendar' DESC LIMIT 1", (key,)).fetchone()
    if row:
        return dict(v=1, key=key, rev=row["rev"], alarms=None if row["inherit"] else
                    settings_for(db, row["source"] + ":" + key))
    return None


def read_rules(db):
    result = []
    for r in db.execute("SELECT * FROM rules"):
        conditions = [{"field": c["field"], "value": c["value"], "not": bool(c["negate"])}
                      for c in db.execute("SELECT * FROM conditions WHERE rule=? ORDER BY position", (r["id"],))]
        result.append(dict(v=1, id=r["id"], name=r["name"], priority=r["priority"], enabled=bool(r["enabled"]),
                           exclude=bool(r["exclude"]), any=bool(r["match_any"]), conditions=conditions,
                           alarms=settings_for(db, "rule:" + r["id"])))
    return result


def apply_config(db, key, rev, data):
    check_config(key, data)
    current = db.execute("SELECT rev FROM sync_heads WHERE key=?", (key,)).fetchone()
    if current and current[0] >= rev:
        return
    kind, identifier = key.split(":", 1)
    if kind == "manual":
        db.execute("DELETE FROM manual WHERE id=?", (identifier,))
        if data:
            db.execute("INSERT INTO manual VALUES(?,?,?,?)", (identifier, data["title"], data["at"], data["origin"]))
        replace_specs(db, key, [data["spec"]] if data else None)
    elif kind == "rule":
        db.execute("DELETE FROM rules WHERE id=?", (identifier,))
        if data:
            db.execute("INSERT INTO rules VALUES(?,?,?,?,?,?)",
                       (identifier, data["name"], data["priority"], data["enabled"], data["any"], data["exclude"]))
            db.executemany("INSERT INTO conditions VALUES(?,?,?,?,?)", [
                (identifier, i, c["field"], c["value"], c["not"]) for i, c in enumerate(data["conditions"])])
        replace_specs(db, key, data and data["alarms"])
    else:
        save_policy(db, identifier, "relay", data)
    db.execute("INSERT INTO sync_heads VALUES(?,?) ON CONFLICT(key) DO UPDATE SET rev=excluded.rev", (key, rev))


def apply_batch(db, info, batch, at):
    """Il chiamante include anche replan() nella stessa transazione."""
    if batch.complete:
        db.execute("DELETE FROM events WHERE calendar=?", (info.id,))
    invalid = 0

    def upsert(key, j):
        nonlocal invalid
        db.execute("DELETE FROM events WHERE calendar=? AND remote=? AND key<>?", (info.id, j["id"], key))
        db.execute("INSERT INTO events VALUES(?,?,?,?) ON CONFLICT(key) DO UPDATE SET "
                   "remote=excluded.remote,etag=excluded.etag", (key, info.id, j["id"], j["etag"]))
        try:
            save_policy(db, key, "calendar", metadata(j, key))
        except (ValueError, KeyError, TypeError, RecursionError):
            invalid += 1
            save_policy(db, key, "calendar", dict(rev=1, alarms=[]))

    for key, master in batch.masters.items():
        upsert(key, master)
    changes = {entry[0]: entry for entry in batch.changes}.values()
    removed = {remote for remote, item, _ in changes if not item}
    live = {item.key for _, item, _ in changes if item and item.series not in removed}
    for _, item, j in changes:
        if not item or item.series in removed:
            continue
        upsert(item.key, j)
        db.execute("INSERT OR REPLACE INTO occurrences VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", (
            item.key, item.master_key, item.original, item.title, item.description, item.place, item.organizer,
            item.start, item.end, item.zone, item.all_day, item.kind))
    for remote in removed:
        row = db.execute("SELECT key FROM events WHERE calendar=? AND remote=?", (info.id, remote)).fetchone()
        if row and row[0] not in live:
            db.execute("DELETE FROM events WHERE key=? OR key IN (SELECT key FROM occurrences WHERE master=?)",
                       (row[0], row[0]))
    db.execute("UPDATE calendars SET cursor=?,last_full=CASE WHEN ? THEN ? ELSE last_full END WHERE id=?",
               (stable_id("cursor", batch.cursor), batch.complete, at, info.id))
    set_option(db, "invalid:" + info.id, invalid)


def occurrences(db):
    for r in db.execute("SELECT o.*,e.calendar,e.remote,e.etag,m.remote AS series FROM occurrences o "
                        "JOIN events e ON o.key=e.key LEFT JOIN events m ON o.master=m.key"):
        yield Occurrence(r["calendar"], r["remote"], r["series"], r["original"], r["title"], r["description"],
                         r["place"], r["organizer"], r["start"], r["end"], r["zone"], bool(r["all_day"]),
                         r["kind"], r["etag"])


def replan(db, at):
    rules = read_rules(db)
    plans = []
    for item in occurrences(db):
        plans.extend(plan_for(item, read_policy(db, item.key), read_policy(db, item.master_key), rules))
    for row in db.execute("SELECT * FROM manual"):
        spec = settings_for(db, "manual:" + row["id"])[0]
        plans.append(Plan(stable_id("manual", row["id"]), row["title"], row["due"], spec, row["origin"]))
    past = {r[0] for r in db.execute("SELECT alarm FROM history WHERE outcome!='cancelled'")}
    stopped = {r[0] for r in db.execute("SELECT run FROM stops")}
    existing = {r["run"]: r for r in db.execute("SELECT * FROM schedule WHERE state='scheduled'")}
    for plan in plans:
        run = plan.run_id
        if plan.alarm_id in past or run in stopped or "fedora" not in plan.spec["d"]:
            continue
        if plan.at < at - GRACE and run not in existing:
            continue
        old = existing.pop(run, None)
        payload = encode(plan.spec)
        if old is not None and (old["title"], old["spec"], old["rule"]) == (plan.title, payload, plan.rule):
            continue
        db.execute("INSERT OR REPLACE INTO schedule VALUES(?,?,?,?,?,?,?,?,?)", (
            run, plan.alarm_id, plan.title, plan.at, payload, plan.origin, plan.occurrence, plan.rule, "scheduled"))
        observe(db, run, "scheduled", at)
    for run in existing:
        db.execute("DELETE FROM schedule WHERE run=? AND state='scheduled'", (run,))
        observe(db, run, "cancelled", at)


def record_due(db, row, at, missed):
    outcome = "missed" if missed else "starting"
    db.execute("INSERT INTO history(run,alarm,title,due,origin,occurrence,rule,outcome) VALUES(?,?,?,?,?,?,?,?)",
               (row["run"], row["alarm"], row["title"], row["due"], row["origin"], row["occurrence"], row["rule"], outcome))
    if missed:
        db.execute("DELETE FROM schedule WHERE run=?", (row["run"],))
        observe(db, row["run"], "missed", at)
    else:
        db.execute("UPDATE schedule SET state='active' WHERE run=?", (row["run"],))


def stop(db, run, by, at, *, requested=None, direct=False):
    row = db.execute("SELECT * FROM schedule WHERE run=?", (run,)).fetchone()
    remote = by != "fedora"
    if direct:
        if by != "android":
            return False
        if not row:
            return bool(db.execute("SELECT 1 FROM history WHERE run=? AND stopped IS NOT NULL", (run,)).fetchone())
        if row["state"] != "active":
            return False
    elif row and remote and not json.loads(row["spec"])["x"]:
        return False
    if row and not remote and row["state"] != "active":
        return False
    if not row and not remote:
        return False
    db.execute("INSERT OR IGNORE INTO stops VALUES(?,?,?)", (run, requested or at, by))
    if row:
        if row["state"] == "active":
            db.execute("UPDATE history SET stopped=?,requested_by=?,outcome='stopped' WHERE run=? AND stopped IS NULL",
                       (at, by, run))
        db.execute("DELETE FROM schedule WHERE run=?", (run,))
        observe(db, run, "stopped" if row["state"] == "active" else "cancelled", at)
        if not remote and json.loads(row["spec"])["x"]:
            queue(db, "stop", run, {"at": at}, at)
    return True
