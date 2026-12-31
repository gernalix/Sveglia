"""Due allarmi reali su un servizio utente temporaneo senza socket Internet."""
import argparse
import json
import os
import shutil
import subprocess
import tempfile
import time
import uuid
from contextlib import closing
from pathlib import Path

from companion.audio import NORMAL, PipeWire, pactl
from companion.storage import apply_config, now_ms, open_db, replan


def run(*args, check=True):
    return subprocess.run(args, check=check, timeout=12, capture_output=True, text=True).stdout.strip()


def until(condition, seconds):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if condition():
            return
        time.sleep(.08)
    raise RuntimeError("Condizione non raggiunta in tempo")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-audible", action="store_true", required=True)
    parser.parse_args()
    if not __debug__:
        raise RuntimeError("Controlli Python obbligatori")
    os.umask(0o077)
    unit = "alarms-qa-" + uuid.uuid4().hex + ".service"
    driver = PipeWire()
    if any(not s.get("corked", False) for s in json.loads(pactl("-f", "json", "list", "sink-inputs"))):
        raise RuntimeError("Flussi già attivi")
    initial = driver.snapshot("")
    sink = initial[0]
    saved = dict.fromkeys(initial[1], 29600)
    with tempfile.TemporaryDirectory() as tmp:
        os.environ["XDG_DATA_HOME"] = tmp
        folder = Path(tmp)
        for binary in ("pactl", "pw-play"):
            (folder / binary).symlink_to(shutil.which(binary))
        with closing(open_db()) as db:
            with db:
                at = now_ms()
                for index in range(2):
                    key = "test" + str(index)
                    config = dict(title="Prova locale", origin="test", at=at + 5000 + index * 450, spec=dict(
                        id=key, a="start", m=0, d=["fedora"], s="pulse", v=False, p=13, x=False))
                    apply_config(db, "manual:" + key, 1, config)
                replan(db, at)

            def count(sql):
                return db.execute("SELECT COUNT(*) FROM " + sql).fetchone()[0]

            def maximum():
                _, levels, muted = driver.snapshot(sink)
                return not muted and all(v == NORMAL for v in levels.values())

            try:
                run("systemd-run", "--user", "--collect", "--unit=" + unit,
                    "--working-directory=" + os.getcwd(), "--setenv=XDG_DATA_HOME=" + tmp,
                    "--setenv=PATH=" + tmp, "--property=NoNewPrivileges=yes", "--property=LimitCORE=0",
                    "--property=RestrictAddressFamilies=AF_UNIX", "--property=UMask=0077",
                    "--property=RuntimeMaxSec=25s", "/usr/bin/python3", "-B", "-m", "companion", "serve")
                assert run("systemctl", "--user", "is-active", unit) == "active"
                assert run("systemctl", "--user", "show", unit, "-p", "RestrictAddressFamilies", "--value") == "AF_UNIX"
                run("systemctl", "--user", "restart", unit)
                assert run("systemctl", "--user", "is-active", unit) == "active"
                assert count("schedule WHERE state='scheduled'") == 2
                assert now_ms() < at + 4000
                driver.restore(sink, saved, True)
                until(lambda: count("history WHERE started IS NOT NULL") == 2, 8)
                assert maximum() and count("audio_snapshot") == 1
                first = db.execute("SELECT run FROM history ORDER BY due").fetchone()[0]
                run("/usr/bin/python3", "-B", "-m", "companion", "stop", first[:14])
                time.sleep(.35)
                assert count("schedule WHERE state='active'") == 1
                assert maximum() and count("audio_snapshot") == 1
                run("/usr/bin/python3", "-B", "-m", "companion", "stop")
                until(lambda: count("audio_snapshot") == 0, 3)
                assert driver.snapshot(sink) == (sink, saved, True)
                assert count("history WHERE outcome='stopped' AND requested_by='fedora'") == 2
                print("OFFLINE_RESTART_OK TWO_STARTED PARTIAL_STOP_OK CLI_STOP_OK MUTED_LEVELS_RESTORED")
            finally:
                try:
                    run("systemctl", "--user", "stop", unit, check=False)
                finally:
                    driver.restore(*initial)
                    assert driver.snapshot(sink) == initial
                    print("ORIGINAL_AUDIO_RESTORED")


if __name__ == "__main__":
    main()
