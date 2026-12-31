"""Prova udibile esplicita, senza account, relay o database dell'utente."""
import argparse
import json
import os
import subprocess
import tempfile
import time
from contextlib import closing
from pathlib import Path
from unittest.mock import Mock

from companion.audio import NORMAL, PipeWire
from companion.service import Engine
from companion.storage import apply_config, now_ms, open_db, replan, stop


def observe_player(player):
    """pw-play è un client nativo PipeWire. Il bridge Pulse non mostra sempre il suo PID."""
    if player.poll() is not None:
        return False
    graph = json.loads(subprocess.check_output(["pw-dump"], timeout=3))
    clients = {item["id"] for item in graph if item["type"].endswith(":Client")
               and str(item.get("info", {}).get("props", {}).get("application.process.id")) == str(player.pid)}
    for item in graph:
        if not item["type"].endswith(":Node"):
            continue
        info = item.get("info", {})
        props = info.get("props", {})
        if info.get("state") == "running" and props.get("media.class") == "Stream/Output/Audio":
            if props.get("client.id") in clients or str(props.get("application.process.id")) == str(player.pid):
                return True
    return False


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--confirm-audible", action="store_true", required=True)
    parser.parse_args()
    os.umask(0o077)
    driver = PipeWire()
    name, channels, muted = driver.snapshot("")
    if not name or not channels:
        raise RuntimeError("Uscita audio non disponibile")
    saved = dict.fromkeys(channels, 29600)
    with tempfile.TemporaryDirectory() as isolated:
        os.environ["XDG_DATA_HOME"] = isolated
        Path(isolated, "sveglia").mkdir(mode=0o700)
        with closing(open_db()) as db:
            engine = Engine(db, driver, Mock(check=lambda _: []))
            start = now_ms()
            config = dict(title="Prova locale", origin="test", at=start + 750, spec=dict(
                id="qa", a="start", m=0, d=["fedora"], s="pulse", v=False, p=25, x=False))
            with db:
                apply_config(db, "manual:qa", 1, config)
                replan(db, start)
            try:
                driver.restore(name, saved, False)
                assert driver.snapshot(name)[1:] == (saved, False)
                time.sleep(0.8)
                engine.tick()
                run, player = next(iter(engine.audio.players.items()))
                snapshot = driver.snapshot(name)
                time.sleep(0.35)
                active = observe_player(player)
                time.sleep(0.65)
                with db:
                    stop(db, run, "fedora", now_ms())
                engine.tick()
                assert all(x == NORMAL for x in snapshot[1].values()) and not snapshot[2]
                assert driver.snapshot(name)[1:] == (saved, False)
                assert not db.execute("SELECT * FROM audio_snapshot").fetchall()
                assert db.execute("SELECT outcome FROM history").fetchone()[0] == "stopped"
                print(json.dumps(dict(output_100=True, stopped=True, channels_restored=True,
                                      player_observed=active, hardware_listening_verified=False)))
            finally:
                try:
                    engine.close()
                finally:
                    driver.restore(name, channels, muted)
                    assert driver.snapshot(name) == (name, channels, muted)
                    print("ORIGINAL_AUDIO_RESTORED")


if __name__ == "__main__":
    main()
