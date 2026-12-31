"""Clock loop indipendente da OAuth, rete e notifiche."""
import json
import signal
import threading
from contextlib import closing

from .audio import Audio, Buttons
from .model import GRACE
from .storage import now_ms, observe, open_db, record_due, setting, stop
from .sync import failed, network_loop, recovered


class Engine:
    def __init__(self, db, driver=None, buttons=None):
        self.db = db
        self.audio = Audio(db, driver)
        self.buttons = buttons or Buttons()
        self.waiting = {}

    def tick(self, at=None):
        realtime = at is None
        at = at or now_ms()
        db = self.db
        with db:
            db.execute("BEGIN IMMEDIATE")
            for row in list(db.execute("SELECT * FROM schedule WHERE state='scheduled' AND due<=?", (at,))):
                record_due(db, row, at, at - row["due"] > GRACE)
            active = {r["run"]: r for r in db.execute("SELECT * FROM schedule WHERE state='active'")}
        for run in self.buttons.check(active):
            with db:
                stop(db, run, "fedora", at)
            active.pop(run, None)
        for run in list(self.audio.players):
            if run not in active:
                self.audio.stop(run)
        if not active and db.execute("SELECT 1 FROM audio_snapshot").fetchone():
            self.audio.recover()
        for run, row in active.items():
            if self.waiting.get(run, 0) > at:
                continue
            try:
                self.audio.play(run, json.loads(row["spec"]), setting(db, "sink"))
            except Exception:
                with db:
                    self.waiting[run] = failed(db, "audio:" + run, "Allarme " + run[:12], "Fedora",
                                               "riproduzione", "AUDIO", at)
                    if db.execute("UPDATE history SET error='AUDIO' WHERE run=? AND error IS NULL", (run,)).rowcount:
                        observe(db, run, "failed", at, "AUDIO")
                continue
            with db:
                fired = now_ms() if realtime else at
                if db.execute("UPDATE history SET started=?,outcome='fired' WHERE run=? AND started IS NULL "
                              "AND stopped IS NULL", (fired, run)).rowcount:
                    observe(db, run, "fired", fired)
                if run in self.waiting:
                    self.waiting.pop(run)
                    recovered(db, "audio:" + run, at)

    def close(self):
        try:
            self.audio.close()
        finally:
            self.buttons.close()


def run_service(path=None):
    exiting = threading.Event()
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: exiting.set())
    with closing(open_db(path)) as db:
        engine = Engine(db)
        workers = [threading.Thread(target=network_loop, args=(path, exiting, calendar), daemon=True)
                   for calendar in (True, False)]
        try:
            for worker in workers:
                worker.start()
            while not exiting.is_set():
                try:
                    engine.tick()
                except Exception:
                    db.rollback()
                    # Un'uscita disconnessa può tornare. Non perdere la foto da ripristinare.
                    exiting.wait(2)
                exiting.wait(0.18)
        finally:
            exiting.set()
            engine.close()
            for worker in workers:
                worker.join(timeout=1)
