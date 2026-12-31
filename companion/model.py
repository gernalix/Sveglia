"""Validazione chiusa del formato v1 e pianificazione deterministica."""
import re
from dataclasses import dataclass
from datetime import datetime
from zoneinfo import ZoneInfo

from .identity import execution_id, occurrence_id, stable_id

DAY = 86_400_000
GRACE = 900_000
PRIVATE_KEY = "svegliaV1"
TARGETS = {"android", "fedora", "band"}
FIELDS = {"title", "description", "place", "organizer", "calendar", "kind", "keywords",
          "weekday", "time", "recurring", "allDay"}


def require(ok):
    if not ok:
        raise ValueError("Formato v1 non valido")


def keys(obj, names):
    require(isinstance(obj, dict) and obj.keys() == set(names.split()))


def valid_id(value):
    return isinstance(value, str) and re.fullmatch(r"[a-zA-Z0-9._-]{1,80}", value) is not None


def valid_key(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) is not None


def integer(value, low=0, high=2**63 - 1):
    return type(value) is int and low <= value <= high


def spec(data):
    keys(data, "id a m d s v p x")
    require(valid_id(data["id"]) and data["a"] in ("start", "end"))
    require(integer(data["m"], -10080, 10080) and integer(data["p"], 1, 100))
    devices = data["d"]
    require(isinstance(devices, list) and 1 <= len(devices) <= len(TARGETS))
    require(all(isinstance(d, str) and d in TARGETS for d in devices) and len(set(devices)) == len(devices))
    require(data["s"] in ("system", "pulse", "steady") and type(data["v"]) is bool and type(data["x"]) is bool)
    return data


def specs(items):
    require(isinstance(items, list) and len(items) <= 32)
    require(len({spec(s)["id"] for s in items}) == len(items))
    return items


def policy(data):
    keys(data, "v key rev alarms")
    require(integer(data["v"], 1, 1) and valid_key(data["key"]) and integer(data["rev"], 1))
    if data["alarms"] is not None:
        specs(data["alarms"])
    return data


def time_range(value):
    parts = value.split("-")
    require(len(parts) == 2 and all(re.fullmatch(r"(?:[01][0-9]|2[0-3]):[0-5][0-9]", p) for p in parts))
    return [int(p[:2]) * 60 + int(p[3:]) for p in parts]


def condition(c):
    keys(c, "field value not")
    k, v = c["field"], c["value"]
    require(isinstance(k, str) and k in FIELDS and isinstance(v, str) and v.strip() and len(v) <= 256)
    require(type(c["not"]) is bool)
    if k == "time":
        time_range(v)
    elif k == "weekday":
        require(all(p.strip() in ("1", "2", "3", "4", "5", "6", "7") for p in v.split(",")))
    elif k in ("recurring", "allDay"):
        require(v in ("true", "false"))
    elif k == "keywords":
        require(all(p.strip() for p in v.split(",")))


def rule(data):
    keys(data, "v id name priority enabled any exclude conditions alarms")
    require(integer(data["v"], 1, 1) and valid_id(data["id"]))
    require(isinstance(data["name"], str) and data["name"].strip() and len(data["name"]) <= 100)
    require(integer(data["priority"], -9999, 9999))
    require(all(type(data[k]) is bool for k in ("enabled", "any", "exclude")))
    require(isinstance(data["conditions"], list) and 1 <= len(data["conditions"]) <= 20)
    for c in data["conditions"]:
        condition(c)
    specs(data["alarms"])
    require(data["exclude"] or data["alarms"])
    return data


@dataclass(frozen=True)
class Occurrence:
    calendar: str
    event: str
    series: str | None
    original: str | None
    title: str
    description: str
    place: str
    organizer: str
    start: int
    end: int
    zone: str
    all_day: bool
    kind: str = "default"
    etag: str = ""

    def __post_init__(self):
        require(self.calendar and self.event and self.end >= self.start)
        ZoneInfo(self.zone)

    @property
    def key(self):
        return occurrence_id(self.calendar, self.event, self.series, self.original)

    @property
    def master_key(self):
        return stable_id("series", self.calendar, self.series) if self.series else None


@dataclass(frozen=True)
class Plan:
    alarm_id: str
    title: str
    at: int
    spec: dict
    origin: str
    occurrence: str | None = None
    rule: str | None = None

    @property
    def run_id(self):
        return execution_id(self.alarm_id, self.at)


def matches(item, c):
    k, v = c["field"], c["value"]
    wanted = v.strip().lower()
    t = datetime.fromtimestamp(item.start / 1000, ZoneInfo(item.zone))
    if k == "time":
        start, end = time_range(v)
        n = t.hour * 60 + t.minute
        ok = start <= n < end if start < end else n >= start or n < end
    elif k == "weekday":
        ok = str(t.isoweekday()) in [p.strip() for p in v.split(",")]
    elif k in ("recurring", "allDay"):
        ok = (item.series is not None if k == "recurring" else item.all_day) == (v == "true")
    elif k == "keywords":
        text = " ".join((item.title, item.description, item.place)).lower()
        ok = any(part.strip() in text for part in wanted.split(","))
    elif k == "kind":
        ok = item.kind == v.strip()
    elif k == "calendar":
        ok = item.calendar.lower() == wanted
    else:
        require(k in ("title", "description", "place", "organizer"))
        ok = wanted in getattr(item, k).lower()
    return ok != c["not"]


def plan_for(item: Occurrence, single: dict | None, series: dict | None, rules: list) -> list[Plan]:
    selected, winning = None, None
    for candidate, key in ((single, item.key), (series, item.master_key)):
        if candidate and policy(candidate)["key"] == key and candidate["alarms"] is not None:
            selected = candidate["alarms"]
            break
    if selected is None:
        for r in sorted(map(rule, rules), key=lambda r: (-r["priority"], r["id"])):
            combine = any if r["any"] else all
            if r["enabled"] and combine(matches(item, c) for c in r["conditions"]):
                if r["exclude"]:
                    return []
                selected, winning = r["alarms"], r["id"]
                break
    plans, seen = [], set()
    for s in selected or []:
        signature = (s["a"], s["m"], tuple(sorted(s["d"])), s["s"], s["v"], s["p"], s["x"])
        if signature in seen:
            continue
        seen.add(signature)
        at = (item.start if s["a"] == "start" else item.end) + s["m"] * 60000
        plans.append(Plan(stable_id("alarm", item.key, s["id"]), item.title, at, s,
                          "rule" if winning else "calendar", item.key, winning))
    return plans
