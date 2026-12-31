"""Relay privato per un solo gruppo di dispositivi. Nessun programma remoto."""
import argparse
import hashlib
import hmac
import json
import os
import sqlite3
import ssl
import sys
import time
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from .model import integer, keys, require, valid_id
from .protocol import check_op, encode

SCHEMA = """
CREATE TABLE IF NOT EXISTS device (
 id TEXT PRIMARY KEY, role TEXT NOT NULL CHECK(role IN ('android','fedora')),
 digest BLOB NOT NULL UNIQUE, revoked INTEGER NOT NULL DEFAULT 0, last_seen INTEGER
);
CREATE UNIQUE INDEX IF NOT EXISTS live_role ON device(role) WHERE revoked=0;
CREATE TABLE IF NOT EXISTS entry (
 seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL, sender TEXT NOT NULL REFERENCES device(id),
 kind TEXT NOT NULL, object_key TEXT NOT NULL, rev INTEGER NOT NULL, payload TEXT NOT NULL, created INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS history ON entry(kind,object_key,seq);
CREATE TABLE IF NOT EXISTS receipt (
 id TEXT PRIMARY KEY, sender TEXT NOT NULL REFERENCES device(id), digest BLOB NOT NULL, result TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS config (
 object_key TEXT PRIMARY KEY, rev INTEGER NOT NULL, payload TEXT NOT NULL
);
PRAGMA user_version=1;
"""


def connect(path):
    db = sqlite3.connect(path, timeout=5)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    return db


def initialize(path):
    with closing(connect(path)) as db:
        version = db.execute("PRAGMA user_version").fetchone()[0]
        if version == 0:
            db.executescript("BEGIN IMMEDIATE;" + SCHEMA + "COMMIT;")
        elif version != 1:
            raise RuntimeError("Migrazione relay necessaria")


def digest(value):
    return hashlib.sha256(value.encode()).digest()


def enroll(db, device, role, token):
    require(valid_id(device) and role in ("android", "fedora"))
    require(32 <= len(token) <= 256 and token.isascii() and all(32 < ord(c) < 127 for c in token))
    with db:
        db.execute("INSERT INTO device(id,role,digest) VALUES(?,?,?)", (device, role, digest(token)))


def revoke(db, device):
    with db:
        require(db.execute("UPDATE device SET revoked=1 WHERE id=?", (device,)).rowcount == 1)


def apply(db, sender, op, now):
    op_id, kind, key = op["id"], op["kind"], op["key"]
    fingerprint = digest(encode(op))
    saved = db.execute("SELECT * FROM receipt WHERE id=?", (op_id,)).fetchone()
    if saved:
        require(saved["sender"] == sender and hmac.compare_digest(saved["digest"], fingerprint))
        return json.loads(saved["result"])
    payload = encode(op["data"])
    result = {"id": op_id, "status": "applied", "rev": 0}
    if kind == "config":
        current = db.execute("SELECT * FROM config WHERE object_key=?", (key,)).fetchone()
        rev = current["rev"] if current else 0
        if op["base"] != rev:
            result.update(status="conflict", rev=rev, current=json.loads(current["payload"]) if current else None)
        else:
            result["rev"] = rev + 1
            db.execute("INSERT INTO config VALUES(?,?,?) ON CONFLICT(object_key) DO UPDATE SET "
                       "rev=excluded.rev,payload=excluded.payload", (key, rev + 1, payload))
    elif kind == "ack":
        original = db.execute("SELECT sender,kind FROM entry WHERE id=?", (key,)).fetchone()
        require(original and original["sender"] != sender and original["kind"] in ("config", "stop"))
    if result["status"] == "applied":
        db.execute("INSERT INTO entry(id,sender,kind,object_key,rev,payload,created) VALUES(?,?,?,?,?,?,?)",
                   (op_id, sender, kind, key, result["rev"], payload, now))
    db.execute("INSERT INTO receipt VALUES(?,?,?,?)", (op_id, sender, fingerprint, encode(result)))
    return result


def exchange(db, token, body, now=None):
    now = now or time.time_ns() // 1_000_000
    keys(body, "v device role cursor ops")
    sender, role, cursor, ops = body["device"], body["role"], body["cursor"], body["ops"]
    require(integer(body["v"], 1, 1) and valid_id(sender) and integer(cursor))
    require(isinstance(ops, list) and len(ops) <= 16)
    with db:
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT * FROM device WHERE id=? AND revoked=0", (sender,)).fetchone()
        if not row or not hmac.compare_digest(row["digest"], digest(token)) or row["role"] != role:
            raise PermissionError
        require(cursor <= db.execute("SELECT coalesce(max(seq),0) FROM entry").fetchone()[0])
        db.execute("UPDATE device SET last_seen=? WHERE id=?", (now, sender))
        results = []
        for op in ops:
            check_op(op, role)
            results.append(apply(db, sender, op, now))
        rows = db.execute("SELECT e.*,d.role FROM entry e JOIN device d ON d.id=e.sender "
                          "WHERE seq>? ORDER BY seq LIMIT 65", (cursor,)).fetchall()
        entries = [dict(seq=r["seq"], id=r["id"], by=r["sender"], role=r["role"], kind=r["kind"],
                        key=r["object_key"], rev=r["rev"], data=json.loads(r["payload"])) for r in rows[:64]]
        devices = [dict(device=d["id"], role=d["role"], seen=d["last_seen"]) for d in db.execute(
            "SELECT id,role,last_seen FROM device WHERE revoked=0")]
        return dict(v=1, results=results, entries=entries, cursor=entries[-1]["seq"] if entries else cursor,
                    more=len(rows) > 64, presence=devices)


class Handler(BaseHTTPRequestHandler):
    server_version = "AlarmsEverywhere"
    sys_version = ""

    def log_message(self, *args):
        pass

    def setup(self):
        super().setup()
        self.connection.settimeout(12)

    def send_json(self, status, result):
        data = encode(result).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        if self.path != "/v1/exchange":
            return self.send_json(404, {})
        auth = self.headers.get("Authorization", "")
        if not auth.startswith("Bearer ") or not 32 <= len(auth[7:]) <= 256:
            return self.send_json(401, {})
        try:
            require(self.headers.get_content_type() == "application/json")
            size = int(self.headers.get("Content-Length", "0"))
            require(1 <= size <= 600000 and "Transfer-Encoding" not in self.headers)
            body = json.loads(self.rfile.read(size))
            with closing(connect(self.server.database)) as db:
                result = exchange(db, auth[7:], body)
        except PermissionError:
            return self.send_json(401, {})
        except (ValueError, KeyError, TypeError, RecursionError, OverflowError):
            return self.send_json(400, {})
        except (sqlite3.Error, OSError):
            return self.send_json(503, {})
        self.send_json(200, result)


class RelayServer(ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        pass


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description="Relay Alarms Everywhere per un solo nucleo")
    parser.add_argument("--db", type=Path, required=True)
    actions = parser.add_subparsers(dest="action", required=True)
    add = actions.add_parser("enroll", help="Legge una chiave casuale da stdin")
    add.add_argument("device")
    add.add_argument("role", choices=["android", "fedora"])
    actions.add_parser("revoke").add_argument("device")
    serve = actions.add_parser("serve")
    serve.add_argument("--port", type=int, default=9443)
    serve.add_argument("--bind", default="127.0.0.1")
    serve.add_argument("--cert")
    serve.add_argument("--key")
    serve.add_argument("--behind-https-proxy", action="store_true")
    args = parser.parse_args()
    args.db.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
    initialize(args.db)
    os.chmod(args.db, 0o600)
    if args.action != "serve":
        with closing(connect(args.db)) as db:
            if args.action == "enroll":
                if sys.stdin.isatty():
                    parser.error("Passa il segreto direttamente con op read in una pipe")
                enroll(db, args.device, args.role, sys.stdin.readline(258).rstrip("\r\n"))
            else:
                revoke(db, args.device)
        return
    if args.behind_https_proxy:
        require(args.bind == "127.0.0.1")
    elif not args.cert or not args.key:
        parser.error("TLS richiesto, oppure proxy HTTPS sullo stesso host")
    with RelayServer((args.bind, args.port), Handler) as server:
        server.database = args.db
        if not args.behind_https_proxy:
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.minimum_version = ssl.TLSVersion.TLSv1_2
            tls.load_cert_chain(args.cert, args.key)
            server.socket = tls.wrap_socket(server.socket, server_side=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
