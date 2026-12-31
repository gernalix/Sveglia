"""Identità e tempi condivisi con il client Android."""
import hashlib
from datetime import datetime
from zoneinfo import ZoneInfo


def stable_id(*parts: str) -> str:
    if any("\x1f" in p for p in parts):
        raise ValueError("Identificatore non valido")
    return hashlib.sha256("\x1f".join(parts).encode()).hexdigest()


def occurrence_id(calendar: str, event: str, series: str | None, original: str | None) -> str:
    if not series:
        return stable_id("once", calendar, event)
    if not original:
        raise ValueError("Occorrenza senza data originale")
    return stable_id("instance", calendar, series, original)


def execution_id(alarm: str, at: int) -> str:
    return stable_id("run", alarm, str(at))


def local_day(date: str, zone: str) -> int:
    return int(datetime.fromisoformat(date).replace(tzinfo=ZoneInfo(zone)).timestamp() * 1000)


def retry_delay(attempt: int, initial: int = 5) -> int:
    return min(3600000, min(600, max(1, initial)) * 1000 * (1 << max(0, min(attempt - 1, 12))))
