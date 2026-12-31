"""Lettura di Calendar v3. La finestra periodica completa ripara anche cambi esterni."""
import json
from dataclasses import dataclass
from datetime import UTC, datetime
from urllib.parse import quote, urlencode
from zoneinfo import ZoneInfo

from .identity import local_day, stable_id
from .model import DAY, PRIVATE_KEY, Occurrence, policy, require
from .net import RemoteError, request

BASE = "https://www.googleapis.com/calendar/v3"


@dataclass(frozen=True)
class Calendar:
    id: str
    name: str
    zone: str
    writable: bool


@dataclass(frozen=True)
class Batch:
    complete: bool
    cursor: str
    changes: list
    masters: dict


def millis(obj, fallback):
    if "date" in obj:
        return local_day(obj["date"], fallback)
    dt = datetime.fromisoformat(obj["dateTime"])
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=ZoneInfo(obj.get("timeZone", fallback)))
    return int(dt.timestamp() * 1000)


def parse_occurrence(info, j):
    if j.get("status") == "cancelled":
        return None
    original = j.get("originalStartTime")
    start = j["start"]
    return Occurrence(
        info.id, j["id"], j.get("recurringEventId"),
        None if not original else original.get("date") or str(millis(original, info.zone)),
        (j.get("summary") or "Senza titolo")[:300], j.get("description", "")[:8192],
        j.get("location", "")[:1000], j.get("organizer", {}).get("email", "")[:320],
        millis(start, info.zone), millis(j["end"], info.zone), start.get("timeZone", info.zone),
        "date" in start, j.get("eventType", "default"), j["etag"],
    )


def metadata(raw, key):
    value = raw.get("extendedProperties", {}).get("private", {}).get(PRIVATE_KEY)
    if value is None:
        return None
    require(isinstance(value, str) and len(value.encode()) <= 1024)
    parsed = policy(json.loads(value))
    return parsed if parsed["key"] == key else None


class Feed:
    def __init__(self, token, fetch=request):
        self.token = token
        self.fetch = fetch

    def pages(self, path, params):
        seen = set()
        items = []
        while True:
            page = self.fetch(BASE + path + "?" + urlencode(params), token=self.token)
            items.extend(page.get("items", []))
            token = page.get("nextPageToken")
            if not token:
                return items, page.get("nextSyncToken")
            require(token not in seen)
            seen.add(token)
            params["pageToken"] = token

    def calendars(self):
        items, _ = self.pages("/users/me/calendarList", {"maxResults": 250})
        return [Calendar(j["id"], j.get("summaryOverride", j.get("summary", "")), j.get("timeZone", "UTC"),
                         j.get("accessRole") in ("owner", "writer"))
                for j in items if j.get("accessRole") != "freeBusyReader"]

    def download(self, info, token, now):
        path = "/calendars/" + quote(info.id, safe="") + "/events"
        params = {"maxResults": 2500, "showDeleted": "true", "singleEvents": "true"}
        if token:
            params["syncToken"] = token
        else:
            params["timeMin"] = datetime.fromtimestamp((now - 8 * DAY) / 1000, UTC).isoformat()
            params["timeMax"] = datetime.fromtimestamp((now + 60 * DAY) / 1000, UTC).isoformat()
        try:
            raw, cursor = self.pages(path, params)
        except RemoteError as error:
            if error.code == 410 and token:
                return self.download(info, None, now)
            raise
        require(isinstance(cursor, str) and cursor)
        changes, masters = [], {}
        for j in {entry["id"]: entry for entry in raw}.values():
            item = parse_occurrence(info, j)
            if item and (item.end < now - 8 * DAY or item.start >= now + 60 * DAY):
                item = None
            changes.append((j["id"], item, j))
        for series in sorted({item.series for _, item, _ in changes if item and item.series}):
            try:
                j = self.fetch(BASE + path + "/" + quote(series, safe=""), token=self.token)
                if j.get("status") != "cancelled":
                    masters[stable_id("series", info.id, series)] = j
                    continue
            except RemoteError as error:
                if error.code not in (404, 410):
                    raise
            changes.append((series, None, {}))
        return Batch(not token, cursor, changes, masters)
