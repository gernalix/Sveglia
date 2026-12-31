import json
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import Mock, patch

from companion import relay
from companion.__main__ import configure, unpair
from companion.audio import Audio, PipeWire, waveform
from companion.google import Batch, Calendar, parse_occurrence
from companion.identity import stable_id
from companion.service import Engine
from companion.storage import (
    V1,
    apply_batch,
    apply_config,
    open_db,
    replan,
    set_option,
    stop,
)
from companion.sync import alert_loop, apply_entry, exchange, failed, pull_calendar, recovered, send_alert


class Driver:
    def __init__(self):
        self.restored = []
        self.saved = ("sink-test", {"left": 12123, "right": 14567}, True)
        self.open = False
        self.fail = False

    def snapshot(self, selected):
        return self.saved

    def loud(self, sink):
        self.open = True

    def start(self, sink, spec):
        if self.fail:
            raise RuntimeError
        return Mock(poll=lambda: None)

    def restore(self, *args):
        self.restored.append(args)
        self.open = False


def manual(key, at):
    return dict(title="Prova", at=at, origin="manual", spec=dict(
        id=key, a="start", m=0, d=["android", "fedora"], s="pulse", v=True, p=80, x=True))


class CompanionTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "store.sqlite"
        self.db = open_db(self.path)
        self.addCleanup(self.db.close)
        self.driver = Driver()
        self.engine = Engine(self.db, self.driver, Mock(check=lambda _: []))
        self.info = Calendar("example", "Prova", "Europe/Rome", False)
        self.event = json.loads(Path("fixtures/event.json").read_text())
        self.rule = json.loads(Path("fixtures/rule.json").read_text())

    def test_opaque_cursor_only_in_keyring(self):
        db = self.db
        with db:
            db.execute("INSERT INTO calendars(id,name,zone,writable) VALUES('example','test','Europe/Rome',0)")
        feed = Mock()
        marker = "synthetic-google-cursor"
        feed.download.return_value = Batch(True, marker, [], {})
        with patch("companion.sync.vault.put") as save, patch("companion.sync.vault.get", return_value=marker):
            pull_calendar(db, self.info, feed, 1000000000)
            save.assert_called_once()
            self.assertEqual(stable_id("cursor", marker), db.execute("SELECT cursor FROM calendars").fetchone()[0])
            self.assertNotIn(marker, "\n".join(db.iterdump()))
            pull_calendar(db, self.info, feed, 1000030000)
            self.assertEqual(marker, feed.download.call_args.args[1])
        with patch("companion.sync.vault.put"), patch("companion.sync.vault.get", return_value="other"):
            pull_calendar(db, self.info, feed, 1000050000)
            self.assertIsNone(feed.download.call_args.args[1])

    def test_reused_event_id_and_cancelled_series(self):
        db = self.db
        instance = parse_occurrence(self.info, self.event)
        master = {instance.master_key: {"id": instance.series, "etag": "tag"}}
        with db:
            db.execute("INSERT INTO calendars(id,name,zone,writable) VALUES('example','test','Europe/Rome',0)")
            apply_batch(db, self.info, Batch(True, "one", [(instance.event, instance, self.event)], master), 100)
            changed = dict(self.event, originalStartTime={"dateTime": "2026-04-04T10:00:00+02:00"})
            current = parse_occurrence(self.info, changed)
            apply_batch(db, self.info, Batch(False, "two", [(current.event, current, changed)], master), 200)
            self.assertNotEqual(current.key, instance.key)
            self.assertEqual([current.key], [r[0] for r in db.execute("SELECT key FROM occurrences")])
            apply_batch(db, self.info, Batch(False, "three", [(instance.series, None, {})], {}), 300)
            self.assertEqual(0, db.execute("SELECT COUNT(*) FROM events").fetchone()[0])
            self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_calendar_reconcile_and_past(self):
        db = self.db
        item = parse_occurrence(self.info, self.event)
        master = {item.master_key: {"id": item.series, "etag": "series-tag"}}
        at = item.start - 3 * 3600000
        with db:
            db.execute("INSERT INTO calendars(id,name,zone,writable) VALUES('example','test','Europe/Rome',0)")
            apply_config(db, "rule:rule-test", 1, self.rule)
            apply_batch(db, self.info, Batch(True, "one", [(item.event, item, self.event)], master), at)
            replan(db, at)
        before = db.execute("SELECT * FROM schedule").fetchone()
        self.assertEqual(item.start - 2 * 3600000, before["due"])
        self.event["start"]["dateTime"] = "2026-03-30T10:30:00+02:00"
        moved = parse_occurrence(self.info, self.event)
        with db:
            apply_batch(db, self.info, Batch(False, "two", [(item.event, moved, self.event)], master), at)
            replan(db, at)
        after = db.execute("SELECT * FROM schedule").fetchone()
        self.assertEqual(after["alarm"], before["alarm"])
        self.assertNotEqual(after["run"], before["run"])
        with db:
            apply_batch(db, self.info, Batch(False, "three", [(item.event, None, {})], {}), at)
            replan(db, at)
        self.assertFalse(db.execute("SELECT * FROM schedule").fetchall())
        with db:
            apply_batch(db, self.info, Batch(True, "four", [(item.event, moved, self.event)], master), at)
            replan(db, at)
        self.engine.tick(after["due"])
        with db:
            stop(db, after["run"], "fedora", after["due"] + 500)
            apply_batch(db, self.info, Batch(True, "five", [], {}), at)
            replan(db, at)
        self.engine.tick(after["due"] + 500)
        self.assertEqual("stopped", db.execute("SELECT outcome FROM history").fetchone()[0])
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())

    def test_stop_opt_out_and_explicit_command(self):
        db = self.db
        item = manual("local-only", 5000)
        item["spec"]["x"] = False
        with db:
            set_option(db, "endpoint", "https://example.invalid")
            apply_config(db, "manual:local-only", 1, item)
            replan(db, 1000)
        run = db.execute("SELECT run FROM schedule").fetchone()[0]

        def send(oid, at, direct=False):
            payload = dict(at=at, direct=True) if direct else dict(at=at)
            entry = dict(by="phone", id=oid, kind="stop", key=run, data=payload, role="android")
            with db:
                apply_entry(db, entry, "unit", at + 42)
            rows = db.execute("SELECT data FROM outbox WHERE kind='ack' AND key=? ORDER BY rowid", (oid,))
            return [json.loads(row[0])["state"] for row in rows]

        self.assertEqual(["received", "failed"], send("early", 2000, True))
        self.engine.tick(5000)
        self.assertEqual(["received", "failed"], send("auto", 5100))
        self.assertEqual("active", db.execute("SELECT state FROM schedule").fetchone()[0])
        self.assertEqual(["received", "applied"], send("direct", 5200, True))
        self.assertEqual(["received", "applied"], send("again", 5300, True))
        self.engine.tick(5400)
        self.assertEqual(5242, db.execute("SELECT stopped FROM history").fetchone()[0])
        self.assertEqual([self.driver.saved], self.driver.restored)

    def test_offline_overlap_and_stop(self):
        db = self.db
        with db:
            for uid in ("a", "b"):
                apply_config(db, "manual:" + uid, 1, manual(uid, 5000))
            replan(db, 1000)
        with closing(open_db(self.path)) as second:
            self.assertEqual(2, second.execute("SELECT count(*) FROM schedule").fetchone()[0])
        self.engine.tick(5000)
        self.assertTrue(self.driver.open)
        runs = list(self.engine.audio.players)
        self.assertEqual(len(runs), 2)
        with db:
            stop(db, runs[0], "android", 6000)
        self.engine.tick(6000)
        self.assertFalse(self.driver.restored)
        with db:
            stop(db, runs[1], "fedora", 7000)
        self.engine.tick(7000)
        self.assertEqual([self.driver.saved], self.driver.restored)
        with db:
            replan(db, 8000)
        self.assertEqual(0, db.execute("SELECT count(*) FROM schedule").fetchone()[0])

    def test_crash_and_missing_output(self):
        self.engine.audio.play("first", {}, "")
        restored = Audio(self.db, self.driver)
        restored.recover()
        self.assertEqual(self.driver.saved, self.driver.restored[-1])
        self.driver.fail = True
        with self.assertRaises(RuntimeError):
            restored.play("second", {})
        self.assertFalse(self.driver.open)
        self.assertEqual(2, len(self.driver.restored))

    def test_audio_missing_alert_while_active_then_restart(self):
        db = self.db
        with db:
            for name in ("telegram", "recovery", "threshold"):
                set_option(db, name, 1)
            set_option(db, "retry", 600)
            apply_config(db, "manual:a", 1, manual("a", 5000))
            replan(db, 1000)
        self.driver.fail = True
        self.engine.tick(5000)
        self.assertEqual(35000, db.execute("SELECT next_try FROM failures").fetchone()[0])
        self.assertEqual(("failed", None), tuple(db.execute("SELECT outcome,started FROM history").fetchone()))
        self.assertFalse(self.driver.open)
        self.assertEqual("active", db.execute("SELECT state FROM schedule").fetchone()[0])
        # Il worker usa una seconda connessione e un trasporto sintetico.
        event = Mock()
        event.is_set.side_effect = [False, True]
        post = Mock(return_value={"ok": True})
        with patch("companion.sync.vault.get", return_value="placeholder"), patch(
                "companion.sync.send_alert", side_effect=lambda conn, _: send_alert(conn, 5100, post)):
            alert_loop(self.path, event)
        post.assert_called_once()
        self.assertIn("PipeWire", post.call_args.kwargs["body"]["text"])
        self.assertNotIn("placeholder", post.call_args.kwargs["body"]["text"])
        self.driver.fail = False
        engine = Engine(db, self.driver, Mock(check=lambda _: []))
        engine.tick(6000)
        self.assertEqual((6000, "AUDIO_RIPRISTINATO", "fired"), tuple(db.execute(
            "SELECT started,error,outcome FROM history").fetchone()))
        self.assertIn("riproduzione ripristinata", db.execute("SELECT message FROM alerts").fetchone()[0])
        self.assertEqual(0, db.execute("SELECT count(*) FROM failures").fetchone()[0])
        engine.close()
        self.assertEqual(self.driver.saved, self.driver.restored[-1])

    def test_stop_with_unavailable_audio_clears_incident(self):
        db = self.db
        with db:
            for name in ("telegram", "recovery", "threshold"):
                set_option(db, name, 1)
            apply_config(db, "manual:a", 1, manual("a", 5000))
            replan(db, 1000)
        self.driver.fail = True
        self.engine.tick(5000)
        run = db.execute("SELECT run FROM schedule").fetchone()[0]
        self.assertIsNotNone(db.execute("SELECT 1 FROM alerts").fetchone())
        with db:
            stop(db, run, "fedora", 5500)
        self.engine.tick(5600)
        self.assertFalse(self.engine.waiting)
        self.assertIsNone(db.execute("SELECT 1 FROM alerts").fetchone())
        self.assertIsNone(db.execute("SELECT 1 FROM failures").fetchone())
        self.assertEqual((None, 5500, "AUDIO"), tuple(db.execute("SELECT started,stopped,error FROM history").fetchone()))
        self.assertIsNone(db.execute("SELECT 1 FROM telemetry WHERE state='fired'").fetchone())

    def test_audio_dropout_does_not_replace_first_start(self):
        db = self.db
        with db:
            apply_config(db, "manual:a", 1, manual("a", 5000))
            replan(db, 1000)
        self.engine.tick(5000)
        player = next(iter(self.engine.audio.players.values()))
        player.poll = Mock(return_value=1)
        player.returncode = 1
        self.engine.tick(6300)
        self.assertFalse(self.driver.open)
        self.engine.tick(11300)
        self.assertEqual((5000, "fired", "AUDIO_RIPRISTINATO"), tuple(db.execute(
            "SELECT started,outcome,error FROM history").fetchone()))
        self.assertEqual(["scheduled", "fired", "failed", "fired"],
                         [r[0] for r in db.execute("SELECT state FROM telemetry ORDER BY rowid")])
        self.engine.close()

    def test_restore_raw_channels(self):
        driver = PipeWire()
        saved = {"left": 13337, "right": 29874}
        with patch("companion.audio.pactl") as run, patch.object(driver, "snapshot", return_value=("io", saved, True)):
            driver.restore("io", saved, True)
            run.assert_any_call("set-sink-volume", "io", "13337", "29874")
            run.assert_any_call("set-sink-mute", "io", "1")
        self.assertEqual(waveform("pulse", self.path.parent).stat().st_size, 64044)

    def test_missed(self):
        with self.db:
            apply_config(self.db, "manual:a", 1, manual("a", 5000))
            replan(self.db, 1)
        self.engine.tick(2000000)
        self.assertEqual("missed", self.db.execute("SELECT outcome FROM history").fetchone()[0])
        self.assertFalse(self.driver.open)

    def test_migration(self):
        path = self.path.with_name("old.sqlite")
        with closing(sqlite3.connect(path)) as old:
            old.executescript(V1)
            old.execute("INSERT INTO settings VALUES('retry','17')")
            old.commit()
        with closing(open_db(path)) as new:
            self.assertEqual(2, new.execute("PRAGMA user_version").fetchone()[0])
            self.assertEqual("17", new.execute("SELECT value FROM settings").fetchone()[0])
        self.assertEqual(0, path.stat().st_mode & 0o077)
        self.assertTrue(path.with_name("old.sqlite.v1.backup").exists())

    def test_real_exchange_and_replay(self):
        server = self.path.with_name("relay.sqlite")
        relay.initialize(server)
        with closing(relay.connect(server)) as backend:
            for device in ("android", "fedora"):
                relay.enroll(backend, device, device, stable_id(device))

            def post(url, method, token, body, timeout):
                return relay.exchange(backend, token, body, 100)

            def phone(op):
                return relay.exchange(backend, stable_id("android"), dict(
                    device="android", role="android", cursor=0, ops=[op], v=1), 200)

            db = self.db
            with db:
                set_option(db, "device", "fedora")
                set_option(db, "endpoint", "https://example.invalid")
            phone(dict(id="cfg", kind="config", key="manual:demo", data=manual("demo", 5000), base=0))
            with patch("companion.sync.vault.get", return_value=stable_id("fedora")):
                exchange(db, 1000, post)
                self.engine.tick(5000)
                run = next(iter(self.engine.audio.players))
                phone(dict(id="halt", kind="stop", key=run, data={"at": 6000}, base=0))
                exchange(db, 6200, post)
                self.engine.tick(6300)
                exchange(db, 7000, post)
            self.assertFalse(self.driver.open)
            self.assertEqual("android", db.execute("SELECT requested_by FROM history").fetchone()[0])
            self.assertEqual(4, backend.execute("SELECT count(*) FROM entry WHERE kind='ack'").fetchone()[0])

    def test_suspended_relay_and_explicit_unpair(self):
        db = self.db
        with db:
            configure(db, "endpoint", "https://example.invalid")
            configure(db, "device", "unit")
            configure(db, "endpoint", "")
            apply_config(db, "manual:demo", 1, manual("demo", 5000))
            replan(db, 1000)
        self.assertEqual(1, db.execute("SELECT count(*) FROM outbox").fetchone()[0])
        self.assertFalse(exchange(db, 2000, Mock(side_effect=AssertionError)))
        with self.assertRaises(ValueError):
            configure(db, "endpoint", "https://other.invalid")
        with self.assertRaises(ValueError):
            unpair(db)
        with patch("companion.__main__.vault.forget", side_effect=RuntimeError):
            with self.assertRaises(RuntimeError):
                unpair(db, True)
        self.assertEqual(1, db.execute("SELECT count(*) FROM outbox").fetchone()[0])
        with patch("companion.__main__.vault.forget") as forget:
            unpair(db, True)
            forget.assert_called_once_with("device_token")
        self.assertEqual(0, db.execute("SELECT count(*) FROM outbox").fetchone()[0])
        self.assertEqual(1, db.execute("SELECT count(*) FROM schedule").fetchone()[0])
        with db:
            configure(db, "endpoint", "https://other.invalid")

    def test_threshold_recovery_and_redaction(self):
        db = self.db
        with db:
            for name in ("telegram", "recovery"):
                set_option(db, name, 1)
            set_option(db, "threshold", 2)
            for i in range(3):
                failed(db, "one", "Test", "Fedora", "modifica", "HTTP-503", i)
                count = db.execute("SELECT count(*) FROM alerts").fetchone()[0]
                self.assertEqual(int(i >= 1), count)
        post = Mock(return_value={"ok": True})
        with patch("companion.sync.vault.get", return_value="placeholder"):
            send_alert(db, 100, post)
            send_alert(db, 200, post)
            post.assert_called_once()
            self.assertNotIn("placeholder", post.call_args.kwargs["body"]["text"])
            with db:
                recovered(db, "one", 250)
            send_alert(db, 62000, post)
            self.assertEqual(post.call_count, 2)
