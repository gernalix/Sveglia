"""Prova esplicita sul dispositivo QA e su PipeWire, con HTTPS effimero sul solo loopback."""
import argparse
import base64
import json
import os
import secrets
import ssl
import subprocess
import tempfile
import threading
import time
from contextlib import ExitStack, closing
from pathlib import Path
from unittest.mock import Mock, patch

from companion import relay, sync
from companion.audio import NORMAL, PipeWire, pactl
from companion.identity import stable_id
from companion.service import Engine
from companion.storage import now_ms, open_db, set_option
from tools.fedora_acceptance import observe_player

QA = "io.github.gernalix.sveglia.qa"


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=10, text=True, stderr=subprocess.DEVNULL).strip()


def cert_pair(root):
    pub = root / "lab.crt"
    private = root / "lab.key"
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                    "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1",
                    "-keyout", private, "-out", pub], capture_output=True, check=True)
    return pub, private


def serve(stack, root):
    cert, key = cert_pair(root)
    encoded = base64.b64encode(ssl.PEM_cert_to_DER_cert(cert.read_text())).decode()
    server = stack.enter_context(relay.RelayServer(("127.0.0.1", 0), relay.Handler))
    server.database = root / "qa.db"
    relay.initialize(server.database)
    desktop = secrets.token_urlsafe(36)
    with closing(relay.connect(server.database)) as db:
        # Credenziale sintetica monouso. Nessun dato personale transita nell'ambiente QA.
        relay.enroll(db, "phone", "android", stable_id("qa", encoded))
        relay.enroll(db, "computer", "fedora", desktop)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(cert, key)
    server.socket = ctx.wrap_socket(server.socket, server_side=True)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    stack.callback(server.shutdown)
    stack.enter_context(patch.object(sync.vault, "get", return_value=desktop))
    client = ssl.create_default_context(cafile=str(cert))
    stack.enter_context(patch("ssl._create_default_https_context", return_value=client))
    remote = "tcp:" + str(server.server_port)
    adb("reverse", "--no-rebind", remote, remote)
    stack.callback(adb, "reverse", "--remove", remote)
    return server.server_port, encoded


def clock_sample():
    # L'istante sul telefono cade dentro la finestra locale del comando.
    readings = []
    for _ in range(5):
        before = now_ms()
        value = adb("shell", "date", "+%s%3N")
        after = now_ms()
        if value.isdigit() and len(value) == 13:
            readings.append((after - before, int(value) - (before + after) // 2))
    if not readings:
        raise RuntimeError("Misura orologio non disponibile")
    return min(readings)


def overlap_ms(desktop_start, desktop_stop, phone_start, phone_stop, clock_offset):
    """Stima la durata in comune sulla scala del computer. Un valore negativo segnala un intervallo vuoto."""
    return min(desktop_stop, phone_stop - clock_offset) - max(desktop_start, phone_start - clock_offset)


def run_trial(db, engine, cert, port):
    with db:
        set_option(db, "endpoint", f"https://127.0.0.1:{port}")
        set_option(db, "device", "computer")
    sync.exchange(db, now_ms())
    assert db.execute("SELECT COUNT(*) FROM failures").fetchone()[0] == 0
    assert adb("shell", "getprop", "ro.kernel.qemu") != "1"
    assert adb("shell", "pm", "path", QA).startswith("package:")
    assert adb("shell", "pm", "path", QA + ".test").startswith("package:")
    command = ["adb", "shell", "am", "instrument", "-w", "-e", "class",
               "io.github.gernalix.sveglia.AlarmAcceptance", "-e", "audible", "yes",
               "-e", "ringMs", "3800", "-e", "qaPort", str(port), "-e", "qaCertificate", cert,
               QA + ".test/androidx.test.runner.AndroidJUnitRunner"]
    rtt, offset = clock_sample()
    player_seen = loud = False
    started = None
    deadline = time.monotonic() + 55
    trial = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    try:
        while trial.poll() is None and time.monotonic() < deadline:
            sync.exchange(db, now_ms())
            engine.tick()
            if engine.audio.players:
                if started is None:
                    started = time.monotonic()
                age = time.monotonic() - started
                if age > 5:
                    raise RuntimeError("Interruzione di sicurezza dopo 5 secondi")
                if not player_seen:
                    player_seen = observe_player(next(iter(engine.audio.players.values())))
                    _, levels, mute = engine.audio.driver.snapshot(engine.audio.sink)
                    loud = not mute and all(v == NORMAL for v in levels.values())
            time.sleep(.10)
    finally:
        engine.close()
        if trial.poll() is None:
            trial.terminate()
        result = trial.communicate(timeout=6)[0]
        for line in result.splitlines():
            if "INSTRUMENTATION_STATUS: ae=" in line:
                line = line[line.index("INSTRUMENTATION_STATUS: ae="):]
            if line.startswith(("INSTRUMENTATION_STATUS: ae=", "OK (", "Tests run:", "java.lang.")):
                print(line[:170])
    entry = db.execute("SELECT * FROM history").fetchone()
    if not entry or not entry["started"] or not entry["stopped"]:
        raise RuntimeError("Nessuna coppia di attivazione e arresto")
    states = {(r["device"], r["state"]): r["at"] for r in db.execute(
        "SELECT device,state,at FROM telemetry WHERE run=? ORDER BY at", (entry["run"],))}
    both = all((device, state) in states for device in ("android", "fedora") for state in ("fired", "stopped"))
    assert both, "Telemetria incompleta per la stessa attivazione"
    request = db.execute("SELECT requested FROM stops WHERE run=?", (entry["run"],)).fetchone()
    assert 'QA_PRIVATE_SCAN_OK' in result
    mobile = states["android", "fired"]
    common = overlap_ms(entry["started"], entry["stopped"], mobile, states["android", "stopped"], offset)
    print(json.dumps(dict(output_100=loud, player_running=player_seen, both_logged=both,
                          stopped_by=entry["requested_by"], desktop_start_ms=entry["started"] - entry["due"],
                          clock_offset_ms=offset, sampling_rtt_ms=rtt,
                          remote_stop_estimate_ms=entry["stopped"] - request[0] + offset if request else None,
                          start_gap_estimate_ms=entry["started"] - mobile + offset,
                          overlap_estimate_ms=common,
                          duration_ms=entry["stopped"] - entry["started"])))
    assert loud and player_seen and both and "OK (1 test)" in result
    assert entry["requested_by"] == "android" and entry["outcome"] == "stopped"
    assert request and entry["started"] < request[0] - offset, "Stop prima dell'avvio sul computer"
    assert common > rtt, "Durata simultanea insufficiente rispetto all'incertezza della misura"
    assert not db.execute("SELECT * FROM audio_snapshot").fetchall()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-audible", action="store_true", required=True)
    parser.parse_args()
    if not __debug__ or not os.getenv("ANDROID_SERIAL"):
        raise RuntimeError("Seleziona un dispositivo fisico autorizzato mediante ANDROID_SERIAL")
    os.umask(0o077)
    driver = PipeWire()
    original = driver.snapshot("")
    if any(not s.get("corked", False) for s in json.loads(pactl("-f", "json", "list", "sink-inputs"))):
        raise RuntimeError("Uscita audio in uso")
    with tempfile.TemporaryDirectory() as tmp, ExitStack() as stack:
        os.environ["XDG_DATA_HOME"] = tmp
        port, cert = serve(stack, Path(tmp))
        with closing(open_db()) as db:
            engine = Engine(db, driver, Mock(check=lambda _: []))
            try:
                run_trial(db, engine, cert, port)
            finally:
                engine.close()
                if driver.snapshot(original[0]) != original:
                    driver.restore(*original)
                assert driver.snapshot(original[0]) == original
                print("ORIGINAL_AUDIO_RESTORED")


if __name__ == "__main__":
    main()
