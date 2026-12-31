"""Interfaccia locale. Le credenziali passano solo da 1Password e Secret Service."""
import argparse
import fcntl
import json
import os
import shutil
import sqlite3
import subprocess
import sys
import uuid
from contextlib import closing, contextmanager
from datetime import datetime

from . import oauth, vault
from .audio import Audio, PipeWire
from .google import Feed
from .model import require, valid_id
from .net import RemoteError, endpoint
from .service import run_service
from .storage import location, now_ms, open_db, replace_specs, replan, set_option, setting, stop


@contextmanager
def lock():
    folder = location()
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    with (folder / "writer.lock").open("a") as handle:
        fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def parse():
    cli = argparse.ArgumentParser(prog="sveglia", description="Alarms Everywhere per Fedora")
    sub = cli.add_subparsers(dest="cmd", required=True)
    for name in ("serve", "recover", "doctor", "status", "history", "oauth", "logout", "calendars", "setup"):
        sub.add_parser(name)
    sub.add_parser("oauth-check", help="Rinnova l'accesso e verifica Calendar senza mostrare dati personali")
    detach = sub.add_parser("unpair", help="Scollega il relay locale, a servizio fermo")
    detach.add_argument("--discard-pending", action="store_true", help="Scarta anche gli invii pendenti")
    secret = sub.add_parser("provision")
    secret.add_argument("field", choices=sorted(vault.FIELDS - {"refresh_token"}))
    secret.add_argument("reference", nargs="?")
    calendar = sub.add_parser("select")
    calendar.add_argument("numbers", nargs="*", type=int, help="Indici del comando calendars")
    config = sub.add_parser("set")
    config.add_argument("option", choices=["endpoint", "device", "sink", "threshold", "retry", "telegram", "recovery", "poll"])
    config.add_argument("value")
    halt = sub.add_parser("stop")
    halt.add_argument("run", nargs="?", help="Prefisso univoco. Senza argomento arresta tutte le sveglie attive")
    test = sub.add_parser("test", help="Programma una prova sul solo computer")
    test.add_argument("--after", type=int, required=True, help="Secondi, minimo 10")
    return cli.parse_args()


def configure(db, name, value):
    if name == "endpoint":
        value = endpoint(value) if value else ""
        old = setting(db, name)
        if old and old != value:
            require(not value or not db.execute("SELECT 1 FROM outbox").fetchone())
        if value and value != setting(db, "paired_endpoint", value):
            raise ValueError("Il dispositivo appartiene già a un altro relay")
        if value:
            set_option(db, "paired_endpoint", value)
    elif name == "device":
        require(valid_id(value))
    elif name == "sink":
        if value:
            PipeWire().snapshot(value)
    elif name in ("threshold", "retry", "poll"):
        low, high = {"threshold": (1, 100), "retry": (1, 600), "poll": (60, 86400)}[name]
        require(low <= int(value) <= high)
    elif name in ("telegram", "recovery"):
        require(value in ("0", "1"))
    else:
        raise ValueError("Impostazione sconosciuta")
    set_option(db, name, value)


def unpair(db, discard_pending=False):
    """Invocare solo col lock del servizio. Lo storico e gli allarmi restano intatti."""
    with db:
        db.execute("BEGIN IMMEDIATE")
        require(not setting(db, "endpoint"))
        require(not db.execute("SELECT 1 FROM schedule WHERE state='active'").fetchone())
        require(discard_pending or not db.execute("SELECT 1 FROM outbox").fetchone())
        for table in ("alerts", "failures"):
            db.execute(f"DELETE FROM {table} WHERE id='relay' OR id IN (SELECT id FROM outbox)")
        db.execute("DELETE FROM outbox")
        db.execute("DELETE FROM receipts")
        db.execute("DELETE FROM sync_heads")
        db.execute("DELETE FROM settings WHERE name IN ('endpoint','paired_endpoint','device','cursor','relay_last')")
        db.execute("UPDATE devices SET last_seen=NULL WHERE id='android'")
        # Se il portachiavi è bloccato l'operazione non autorizza il riuso della credenziale.
        vault.forget("device_token")


def setup(db):
    print("Configurazione personale · Invio conserva il valore corrente")
    fields = [("endpoint", "Indirizzo HTTPS del relay"), ("device", "ID assegnato al computer"),
              ("sink", "Nome uscita PipeWire"), ("threshold", "Soglia di errori consecutivi"),
              ("retry", "Attesa iniziale in secondi"), ("poll", "Intervallo Calendar in secondi"),
              ("telegram", "Telegram (0/1)"), ("recovery", "Avviso di ripristino (0/1)")]
    with db:
        for name, label in fields:
            value = input(label + " · ").strip()
            if value:
                configure(db, name, value)
    for field in sorted(vault.FIELDS - {"refresh_token"}):
        reference = input("Riferimento 1Password NOME/CAMPO per " + field + " (facoltativo) · ").strip()
        if reference:
            vault.provision(field, reference)


def select_calendars(db, numbers):
    calendars = sorted(Feed(oauth.access()).calendars(), key=lambda c: c.id)
    if numbers is None:
        for i, calendar in enumerate(calendars, 1):
            print(i, repr(calendar.name), calendar.zone)
        return
    require(all(1 <= i <= len(calendars) for i in numbers))
    chosen = [calendars[i - 1] for i in set(numbers)]
    with db:
        for row in list(db.execute("SELECT id FROM calendars")):
            if row["id"] not in {c.id for c in chosen}:
                db.execute("DELETE FROM calendars WHERE id=?", (row["id"],))
        for c in chosen:
            db.execute("INSERT INTO calendars(id,name,zone,writable) VALUES(?,?,?,?) ON CONFLICT(id) "
                       "DO UPDATE SET name=excluded.name,zone=excluded.zone,writable=excluded.writable,cursor=NULL",
                       (c.id, c.name, c.zone, c.writable))
        replan(db, now_ms())


def doctor(db):
    print("SQLite", db.execute("PRAGMA quick_check").fetchone()[0])
    for command in ("pw-play", "pactl", "secret-tool", "op", "notify-send"):
        print(command, "disponibile" if shutil.which(command) else "assente")
    print("Lettore 1Password", "disponibile" if os.access(os.path.expanduser("~/.local/bin/op-runtime-read"), os.X_OK)
          else "non configurato")
    try:
        _, channels, _ = PipeWire().snapshot(setting(db, "sink"))
        print("Uscita audio disponibile ·", len(channels), "canali")
    except Exception:
        print("Uscita audio non disponibile")
    for table in ("calendars", "outbox", "failures", "audio_snapshot", "alerts"):
        print(table, db.execute("SELECT count(*) FROM " + table).fetchone()[0])
    for row in db.execute("SELECT target,operation,count,code FROM failures"):
        print(*row)
    print("Relay", "configurato" if setting(db, "endpoint") else "disattivato")
    print("Metadati non validi", db.execute("SELECT coalesce(sum(value),0) FROM settings WHERE name LIKE 'invalid:%'").fetchone()[0])


def command(db, args):
    if args.cmd == "recover":
        with lock():
            Audio(db).recover()
    elif args.cmd == "unpair":
        with lock():
            unpair(db, args.discard_pending)
        print("Relay dissociato localmente. Revoca il dispositivo anche sul server.")
    elif args.cmd == "setup":
        setup(db)
    elif args.cmd == "provision":
        vault.provision(args.field, args.reference or input("Riferimento 1Password NOME/CAMPO · ").strip())
    elif args.cmd == "oauth":
        print("Alarms Everywhere leggerà l'elenco dei calendari e gli eventi dei calendari scelti "
              "per programmare le sveglie. I dati restano disponibili sul computer anche offline.\n"
              "Informativa su https://github.com/gernalix/Sveglia/blob/main/docs/PRIVACY.md\n"
              "Completa il consenso nel browser entro 3 minuti. Se Google blocca l'accesso, "
              "premi Ctrl+C qui per terminare l'attesa. Con Protezione avanzata serve un'app verificata.",
              flush=True)
        oauth.authorize()
        print("Consenso Google salvato. Calendar API ha risposto.")
    elif args.cmd == "oauth-check":
        oauth.check_access()
        print("Accesso Google rinnovato. Calendar API ha risposto.")
    elif args.cmd == "logout":
        vault.forget("refresh_token")
    elif args.cmd in ("select", "calendars"):
        select_calendars(db, getattr(args, "numbers", None))
    elif args.cmd == "set":
        with db:
            configure(db, args.option, args.value)
    elif args.cmd == "doctor":
        doctor(db)
    elif args.cmd == "test":
        require(10 <= args.after <= 3600)
        uid = str(uuid.uuid4())
        spec = dict(id=uid, a="start", m=0, d=["fedora"], s="pulse", v=False, p=100, x=False)
        with db:
            db.execute("INSERT INTO manual VALUES(?,?,?,?)", (uid, "Prova locale", now_ms() + args.after * 1000, "test"))
            replace_specs(db, "manual:" + uid, [spec])
            replan(db, now_ms())
        print("Prova programmata. Arresta con sveglia stop")
    elif args.cmd == "stop":
        with db:
            db.execute("BEGIN IMMEDIATE")
            rows = [r[0] for r in db.execute("SELECT run FROM schedule WHERE state='active'")
                    if not args.run or r[0].startswith(args.run)]
            if args.run:
                require(len(rows) == 1)
            for run in rows:
                stop(db, run, "fedora", now_ms())
        print("Arresti richiesti", len(rows))
    elif args.cmd == "status":
        for r in db.execute("SELECT run,due,state,title FROM schedule ORDER BY due"):
            print(r["run"][:12], datetime.fromtimestamp(r["due"] / 1000).astimezone().isoformat(),
                  r["state"], repr(r["title"]))
    elif args.cmd == "history":
        for row in db.execute("SELECT * FROM history ORDER BY due DESC LIMIT 100"):
            print(json.dumps(dict(row), ensure_ascii=True))


def main():
    os.umask(0o077)
    args = parse()
    if args.cmd == "serve":
        with lock():
            run_service()
        return
    with closing(open_db()) as db:
        command(db, args)


if __name__ == "__main__":
    try:
        main()
    except oauth.AuthorizationError as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
    except RemoteError as error:
        if error.code in (400, 401):
            print("Verifica il client Google Desktop e ripeti il consenso con sveglia oauth.", file=sys.stderr)
        else:
            print("Servizio remoto non disponibile. Codice", error.code, file=sys.stderr)
        sys.exit(1)
    except (OSError, sqlite3.Error, ValueError, RuntimeError, subprocess.SubprocessError, KeyError) as error:
        print("Operazione non riuscita. Controlla configurazione e servizio con sveglia doctor.",
              type(error).__name__, file=sys.stderr)
        sys.exit(1)
