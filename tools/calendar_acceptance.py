"""Confronta due pianificatori reali con le stesse pagine Calendar sintetiche, senza OAuth."""
import argparse
import base64
import gzip
import json
import os
import subprocess
import tempfile
from contextlib import closing
from datetime import UTC, datetime
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

from companion import sync
from companion.google import Calendar, Feed, parse_occurrence
from companion.identity import execution_id, stable_id
from companion.model import DAY, PRIVATE_KEY
from companion.storage import now_ms, open_db
from tools.paired_acceptance import QA, adb

INFO = Calendar("calendar-qa.invalid", "Prova", "UTC", True)
MINUTE = 60_000
SERIES = "seriesqa"


def scenario(at):
    first = at + DAY
    second = first + DAY
    moved = first + 25 * MINUTE
    once = at + 180 * MINUTE

    def when(stamp):
        return {"dateTime": datetime.fromtimestamp(stamp / 1000, UTC).isoformat(), "timeZone": "UTC"}

    def instance(name, stamp, original=None):
        raw = dict(id=name, etag="v" + str(stamp), summary="QA", start=when(stamp), end=when(stamp + 30 * MINUTE))
        if original is not None:
            raw.update(recurringEventId=SERIES, originalStartTime=when(original))
        return raw

    def attach(raw, minutes, revision=1):
        key = (stable_id("series", INFO.id, SERIES) if raw["id"] == SERIES
               else parse_occurrence(INFO, raw).key)
        alarms = None if minutes is None else [
            dict(id="spec-qa", a="start", m=minutes, d=["android", "fedora"], s="pulse", v=False, p=10, x=True)]
        value = json.dumps(dict(v=1, key=key, rev=revision, alarms=alarms), separators=(",", ":"))
        return dict(raw, extendedProperties={"private": {PRIVATE_KEY: value}}, etag=raw["etag"] + str(revision))

    def expected(raw, minutes):
        item = parse_occurrence(INFO, raw)
        due = item.start + minutes * MINUTE
        return [execution_id(stable_id("alarm", item.key, "spec-qa"), due), due]

    pages = []

    def step(items, planned, master=None):
        i = len(pages) + 1
        pages.append(dict(page=dict(items=items, nextSyncToken="page" + str(i)),
                          master=master, expected=sorted(planned)))

    single = attach(instance("single", once), -5)
    changed = attach(instance("single", once + 17 * MINUTE), -5, 2)
    step([single], [expected(single, -5)])
    step([changed], [expected(changed, -5)])
    step([dict(id="single", status="cancelled")], [])
    master = dict(id=SERIES, etag="master")
    default = attach(master, -15)
    a, b = instance("first", first, first), instance("second", second, second)
    step([a, b], [expected(a, -15), expected(b, -15)], default)
    exception = attach(instance("first", moved, first), -4)
    step([exception], [expected(exception, -4), expected(b, -15)], default)
    updated = attach(master, -30, 2)
    step([b], [expected(exception, -4), expected(b, -30)], updated)
    inherit = attach(exception, None, 2)
    step([inherit], [expected(inherit, -30), expected(b, -30)], updated)
    step([dict(id=SERIES, status="cancelled")], [])
    return {"at": at, "steps": pages}


def desktop(data):
    cursors = {}
    with tempfile.TemporaryDirectory() as folder, closing(open_db(Path(folder) / "qa.sqlite")) as db, \
            patch.object(sync.vault, "get", side_effect=cursors.__getitem__), \
            patch.object(sync.vault, "put", side_effect=cursors.__setitem__):
        with db:
            db.execute("INSERT INTO calendars(id,name,zone,writable) VALUES(?,?,?,1)", (INFO.id, INFO.name, INFO.zone))
        for i, step in enumerate(data["steps"]):
            def fetch(url, token, index=i, document=step):
                assert token == "synthetic"
                parts = urlsplit(url)
                if parts.path.endswith("/events/" + SERIES):
                    assert document["master"]
                    return document["master"]
                assert parts.path.endswith("/events")
                params = parse_qs(parts.query)
                assert params.get("syncToken") == (["page" + str(index)] if index else None)
                return document["page"]

            sync.pull_calendar(db, INFO, Feed("synthetic", fetch), data["at"] + i)
            scheduled = [list(r) for r in db.execute("SELECT run,due FROM schedule ORDER BY run")]
            assert scheduled == step["expected"], i
            assert not db.execute("PRAGMA foreign_key_check").fetchall()
        assert not db.execute("SELECT * FROM occurrences").fetchall()
        assert not db.execute("SELECT * FROM history").fetchall()
        return len(data["steps"])


def encoded(data):
    raw = json.dumps(data, separators=(",", ":")).encode()
    assert len(raw) < 32768
    return base64.urlsafe_b64encode(gzip.compress(raw, mtime=0)).decode()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--physical-qa", action="store_true", required=True)
    parser.parse_args()
    if not __debug__ or not os.getenv("ANDROID_SERIAL") or adb("shell", "getprop", "ro.kernel.qemu") == "1":
        raise RuntimeError("Seleziona un dispositivo fisico autorizzato mediante ANDROID_SERIAL")
    os.umask(0o077)
    data = scenario(now_ms())
    print("FEDORA_CALENDAR_STEPS", desktop(data), flush=True)
    run = subprocess.run(["adb", "shell", "am", "instrument", "-w", "-e", "class",
                          "io.github.gernalix.sveglia.CalendarAcceptance", "-e", "calendarFixture", encoded(data),
                          QA + ".test/androidx.test.runner.AndroidJUnitRunner"], capture_output=True, timeout=60, text=True)
    for line in run.stdout.splitlines():
        if "INSTRUMENTATION_STATUS: ae=" in line:
            line = line[line.index("INSTRUMENTATION_STATUS: ae="):]
        if line.startswith(("INSTRUMENTATION_STATUS: ae=", "OK (", "Tests run:")):
            print(line[:120])
    assert run.returncode == 0 and "OK (1 test)" in run.stdout and "CALENDAR_8_CLEAN" in run.stdout


if __name__ == "__main__":
    main()
