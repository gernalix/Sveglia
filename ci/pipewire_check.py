"""Prove reali del trasporto audio su un'uscita virtuale privata, solo nel container CI."""
import json
import os
import signal
import subprocess
import sys
import time
from contextlib import closing
from pathlib import Path

from companion.audio import NORMAL, PipeWire, pactl
from companion.storage import apply_config, now_ms, open_db, replan, set_option
from tools.service_acceptance import until

SINK = "ae_ci"
CLI = [sys.executable, "-B", "-m", "companion"]


def playing():
    graph = json.loads(subprocess.check_output(["pw-dump"], timeout=4))
    return {entry["id"] for entry in graph if entry["type"].endswith(":Node")
            and entry.get("info", {}).get("state") == "running"
            and entry.get("info", {}).get("props", {}).get("media.class") == "Stream/Output/Audio"}


def service():
    return subprocess.Popen([*CLI, "serve"], start_new_session=True)


def cli(*args):
    subprocess.run([*CLI, *args], check=True, timeout=7)


def exercise(db):
    driver = PipeWire()
    rows = json.loads(pactl("-f", "json", "list", "sinks"))
    assert [r["name"] for r in rows] == [SINK]
    sink, levels, _ = driver.snapshot(SINK)
    assert len(levels) == 2
    original = (sink, dict(zip(levels, (29600, 38000), strict=True)), True)
    driver.restore(*original)
    loud = (sink, dict.fromkeys(levels, NORMAL), False)
    start = now_ms()
    with db:
        set_option(db, "sink", SINK)
        for i in range(2):
            key = "ci" + str(i)
            apply_config(db, "manual:" + key, 1, {
                "title": "Synthetic", "at": start + 1200 + i * 120, "origin": "ci",
                "spec": dict(id=key, a="start", m=0, d=["fedora"], s="pulse", v=False, p=30, x=False),
            })
        replan(db, start)

    def count(source):
        return db.execute("SELECT COUNT(*) FROM " + source).fetchone()[0]

    assert count("schedule") == 2
    child = service()
    try:
        until(lambda: count("history WHERE started IS NOT NULL") == 2 and len(playing()) == 2, 10)
        assert count("audio_snapshot") == 1 and driver.snapshot(SINK) == loud
        first = list(db.execute("SELECT run,started FROM history ORDER BY due"))
        # Interrompi esclusivamente il gruppo del servizio appena creato, inclusi i due pw-play.
        os.killpg(child.pid, signal.SIGKILL)
        assert child.wait(timeout=5) == -signal.SIGKILL
        assert count("audio_snapshot") == 1
        cli("recover")
        assert driver.snapshot(SINK) == original and count("audio_snapshot") == 0
        print("CRASH_RECOVERY_OK")
        child = service()
        until(lambda: len(playing()) == 2, 8)
        # Attendi oltre la durata di un singolo segnale per controllare la ripetizione.
        time.sleep(2.4)
        until(lambda: len(playing()) == 2, 5)
        assert driver.snapshot(SINK) == loud
        assert list(db.execute("SELECT run,started FROM history ORDER BY due")) == first
        cli("stop", first[0]["run"][:14])
        until(lambda: len(playing()) == 1 and count("schedule") == 1, 5)
        assert driver.snapshot(SINK) == loud and count("audio_snapshot") == 1
        cli("stop")
        until(lambda: count("audio_snapshot") == 0 and not playing(), 5)
        assert driver.snapshot(SINK) == original
        assert count("history WHERE outcome='stopped' AND requested_by='fedora'") == 2
        assert count("telemetry WHERE state='fired'") == 2 and count("telemetry WHERE state='stopped'") == 2
        assert db.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
        assert not db.execute("PRAGMA foreign_key_check").fetchall()
        print("OFFLINE_RESTART_OK REPEAT_OK OVERLAP_OK CLI_STOP_OK CHANNELS_AND_MUTE_RESTORED")
    finally:
        if child.poll() is None:
            child.terminate()
            child.wait(timeout=8)


if __name__ == "__main__":
    if not (__debug__ and os.getuid() == 10001 and Path("/.dockerenv").is_file()
            and not Path("/dev/snd").exists() and os.getenv("XDG_RUNTIME_DIR") == "/tmp/runtime"
            and os.getenv("XDG_DATA_HOME") == "/tmp/home/data"):
        raise RuntimeError("È necessario il container isolato di collaudo")
    with closing(open_db()) as store:
        exercise(store)
