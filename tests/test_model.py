import json
import unittest
from dataclasses import replace
from pathlib import Path
from unittest.mock import Mock

from companion.google import Calendar, Feed, metadata, parse_occurrence
from companion.model import PRIVATE_KEY, matches, plan_for, policy, rule
from companion.net import RemoteError


class EventTests(unittest.TestCase):
    def setUp(self):
        self.info = Calendar("example", "Prova", "Europe/Rome", True)
        self.raw = json.loads(Path("fixtures/event.json").read_text())
        self.item = parse_occurrence(self.info, self.raw)
        self.rule = rule(json.loads(Path("fixtures/rule.json").read_text()))

    def test_parity_and_overrides(self):
        item, r = self.item, self.rule
        alarms = plan_for(item, None, None, [r, r])
        self.assertEqual(len(alarms), 2)
        self.assertEqual("ff7183e23a42e473dbf0aa1b89c26bbc97c477bcb82d9ad36456dc1931543fcf", alarms[0].run_id)
        self.assertEqual(alarms[1].at - alarms[0].at, 90 * 60000)
        self.assertEqual(item.key, replace(item, event="moved").key)
        exclude = dict(r, priority=22, exclude=True, id="exclusion")
        self.assertEqual([], plan_for(item, None, None, [r, exclude]))
        series = dict(v=1, key=item.master_key, rev=3, alarms=r["alarms"])
        single = dict(v=1, key=item.key, rev=1, alarms=[])
        self.assertEqual([], plan_for(item, single, series, [r]))
        self.assertEqual(2, len(plan_for(item, dict(single, alarms=None), series, [exclude])))
        self.assertFalse(matches(item, {"field": "time", "value": "23:00-10:00", "not": False}))
        self.assertTrue(matches(item, {"field": "time", "value": "23:00-10:01", "not": False}))
        self.assertEqual([], plan_for(item, None, None, [dict(r, enabled=False)]))

    def test_metadata(self):
        p = dict(v=1, key=self.item.key, alarms=self.rule["alarms"], rev=1)
        raw = {"extendedProperties": {"private": {PRIVATE_KEY: json.dumps(p)}}}
        self.assertEqual(p, metadata(raw, p["key"]))
        self.assertIsNone(metadata(raw, "other"))
        for bad in [dict(p, v=True), dict(p, rev=0), dict(p, action="unknown"), dict(p, alarms=[{}])]:
            with self.assertRaises(ValueError):
                policy(bad)

    def test_latest_page_supersedes_tombstone(self):
        fetch = Mock(side_effect=[
            {"items": [{"status": "cancelled", "id": self.item.event}], "nextPageToken": "more"},
            {"items": [self.raw], "nextSyncToken": "ok"},
            {"id": self.item.series, "etag": "master"},
        ])
        batch = Feed("test", fetch).download(self.info, "cursor", self.item.start)
        self.assertEqual(len(batch.changes), 1)
        self.assertEqual(self.item, batch.changes[0][1])

    def test_paged_delta(self):
        fetch = Mock(side_effect=[
            RemoteError(410), {"items": [self.raw], "nextPageToken": "more"},
            {"items": [{"status": "cancelled", "id": "gone"}], "nextSyncToken": "ok"},
            {"id": "test_series", "etag": "master"},
        ])
        batch = Feed("test", fetch).download(self.info, "cursor", self.item.start)
        self.assertTrue(batch.complete)
        self.assertEqual(batch.cursor, "ok")
        self.assertEqual(len(batch.changes), 2)
        self.assertIsNone(batch.changes[1][1])
        self.assertIn(self.item.master_key, batch.masters)
        self.assertNotIn("timeMin", fetch.call_args_list[0].args[0])
        self.assertIn("timeMin", fetch.call_args_list[1].args[0])
        self.assertIn("pageToken", fetch.call_args_list[2].args[0])
