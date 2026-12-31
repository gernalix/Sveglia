"""Controllo PipeWire tramite pactl e pw-play con recupero della singola uscita."""
import json
import math
import os
import shutil
import struct
import subprocess
import time
import wave
from pathlib import Path

from .model import require
from .protocol import encode
from .storage import location

NORMAL = 65536


def waveform(sound, folder=None):
    """Segnale acustico originale, con brevi rampe per evitare scatti."""
    directory = Path(folder or location())
    require(sound in ("system", "pulse", "steady"))
    path = directory / (sound + ".wav")
    if path.exists() and path.stat().st_size == 64044:
        return path
    temporary = path.with_suffix(".part")
    freq = {"system": 760, "pulse": 930, "steady": 640}[sound]
    with wave.open(str(temporary), "wb") as stream:
        stream.setparams((1, 2, 16000, 0, "NONE", "NONE"))
        pulse, duration = {"system": (1.0, 0.63), "pulse": (0.32, 0.19), "steady": (2, 1.94)}[sound]
        data = bytearray()
        for i in range(32000):
            t = i / 16000
            phase = t % pulse
            env = max(0, min(1, phase * 90, (duration - phase) * 90, (2 - t) * 90))
            data.extend(struct.pack("<h", int(14000 * env * math.sin(2 * math.pi * freq * t))))
        stream.writeframes(data)
    os.chmod(temporary, 0o600)
    temporary.replace(path)
    return path


def pactl(*args):
    return subprocess.run(["pactl", *args], check=True, timeout=4, capture_output=True, text=True).stdout.strip()


class PipeWire:
    def snapshot(self, selected):
        sink = selected or pactl("get-default-sink")
        rows = json.loads(pactl("-f", "json", "list", "sinks"))
        for row in rows:
            if row["name"] == sink:
                channels = {k: v["value"] for k, v in row["volume"].items()}
                require(channels and all(type(v) is int and v >= 0 for v in channels.values()))
                return sink, channels, row["mute"]
        raise RuntimeError("Uscita audio non disponibile")

    def loud(self, sink):
        pactl("set-sink-volume", sink, str(NORMAL))
        pactl("set-sink-mute", sink, "0")
        _, levels, muted = self.snapshot(sink)
        require(not muted and all(v == NORMAL for v in levels.values()))

    def restore(self, sink, channels, muted):
        _, current, _ = self.snapshot(sink)
        require(set(current) == set(channels))
        if muted:
            pactl("set-sink-mute", sink, "1")
        pactl("set-sink-volume", sink, *(str(channels[key]) for key in current))
        pactl("set-sink-mute", sink, "1" if muted else "0")
        _, levels, mute = self.snapshot(sink)
        require(levels == channels and bool(muted) == mute)

    def start(self, sink, spec):
        proc = subprocess.Popen(
            ["pw-play", "--target=" + sink, f"--volume={spec['p'] / 100:.2f}", str(waveform(spec["s"]))],
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        try:
            proc.wait(timeout=0.12)
        except subprocess.TimeoutExpired:
            return proc
        raise RuntimeError("Uscita non avviata")


def terminate(proc):
    if proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(timeout=1)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=2)


class Audio:
    def __init__(self, db, driver=None):
        self.db = db
        self.driver = driver or PipeWire()
        self.sink = None
        self.players = {}

    def recover(self):
        require(not self.players)
        for row in list(self.db.execute("SELECT * FROM audio_snapshot")):
            self.driver.restore(row["sink"], json.loads(row["channels"]), bool(row["muted"]))
            with self.db:
                self.db.execute("DELETE FROM audio_snapshot WHERE sink=?", (row["sink"],))
        self.sink = None

    def play(self, run, spec, selected=""):
        if run in self.players and self.players[run].poll() is None:
            return
        previous = self.players.pop(run, None)
        try:
            if previous is not None and previous.returncode:
                raise RuntimeError("Riproduzione interrotta")
            if self.sink is None:
                self.recover()
                sink, channels, muted = self.driver.snapshot(selected)
                # Il commit FULL precede ogni comando che può modificare volume o mute.
                with self.db:
                    self.db.execute("INSERT INTO audio_snapshot VALUES(?,?,?)", (sink, encode(channels), muted))
                self.driver.loud(sink)
                self.sink = sink
            self.players[run] = self.driver.start(self.sink, spec)
        except Exception:
            if not self.players:
                self.recover()
            raise

    def stop(self, run):
        player = self.players.pop(run, None)
        if player is not None:
            terminate(player)
        if not self.players:
            self.recover()

    def close(self):
        for run in list(self.players):
            terminate(self.players.pop(run))
        self.recover()


class Buttons:
    """L'azione desktop è facoltativa. Il comando locale resta sempre disponibile."""
    def __init__(self):
        self.visible = {}
        self.sent = set()

    def check(self, active):
        for run in list(self.visible):
            proc, started = self.visible[run]
            if run not in active:
                terminate(proc)
                self.visible.pop(run)
            elif proc.poll() is not None:
                self.visible.pop(run)
                if proc.communicate()[0].strip() == b"stop":
                    yield run
            elif time.monotonic() - started > 86400:
                terminate(proc)
                self.visible.pop(run)
        self.sent.intersection_update(active)
        for run in set(active) - self.sent:
            self.sent.add(run)
            if shutil.which("notify-send"):
                try:
                    self.visible[run] = (subprocess.Popen(
                        ["notify-send", "--app-name=Alarms Everywhere", "--urgency=critical", "--expire-time=0",
                         "--action=stop=Arresta", "Alarms Everywhere", "Allarme in corso"],
                        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                    ), time.monotonic())
                except OSError:
                    pass

    def close(self):
        for proc, _ in self.visible.values():
            terminate(proc)
        self.visible.clear()
