import json
import secrets
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from companion import relay, vault
from companion.identity import stable_id
from companion.net import NoRedirect, endpoint


class RelayTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "relay.db"
        relay.initialize(self.path)
        self.db = relay.connect(self.path)
        self.addCleanup(self.db.close)
        self.tokens = {role: secrets.token_urlsafe(32) for role in ("android", "fedora")}
        for role, token in self.tokens.items():
            relay.enroll(self.db, role + "-unit", role, token)
        self.config = dict(id="op1", kind="config", key="rule:rule-test", base=0,
                           data=json.loads(Path("fixtures/rule.json").read_text()))

    def send(self, *ops, role="android", cursor=0):
        return relay.exchange(self.db, self.tokens[role],
                              dict(v=1, device=role + "-unit", role=role, cursor=cursor, ops=list(ops)))

    def test_duplicates_conflicts_and_delete(self):
        sent = self.send(self.config)
        self.assertEqual(self.send(self.config)["entries"], sent["entries"])
        with self.assertRaises(ValueError):
            self.send(dict(self.config, data=None))
        conflict = self.send(dict(self.config, id="op2", data=None), role="fedora")["results"][0]
        self.assertEqual("conflict", conflict["status"])
        self.assertEqual(conflict["current"], self.config["data"])
        deleted = self.send(dict(self.config, id="op3", base=1, data=None), role="fedora", cursor=1)
        self.assertIsNone(deleted["entries"][0]["data"])
        self.assertEqual(deleted["entries"][0]["rev"], 2)

    def test_stop_receipt_and_offline_catchup(self):
        stop = dict(id="s", kind="stop", key=stable_id("run"), base=0, data={"at": 500})
        self.send(stop)
        self.assertEqual(self.send(role="fedora")["entries"][0]["key"], stop["key"])
        for stage in ("received", "applied"):
            self.send(dict(id=stage, kind="ack", key="s", base=0, data=dict(at=501, state=stage)), role="fedora")
        self.assertEqual(2, len(self.send(cursor=1)["entries"]))
        for n in range(65):
            self.send(dict(stop, id=f"next-{n}"))
        first = self.send(role="fedora")
        self.assertTrue(first["more"])
        self.assertEqual(4, len(self.send(role="fedora", cursor=first["cursor"])["entries"]))

    def test_direct_stop_only_from_phone(self):
        request = dict(id="s", kind="stop", key=stable_id("run"), base=0, data={"at": 500, "direct": True})
        with self.assertRaises(ValueError):
            self.send(request, role="fedora")
        with self.assertRaises(ValueError):
            self.send(dict(request, data={"at": 500, "direct": 1}))
        self.assertEqual("applied", self.send(request)["results"][0]["status"])

    def test_bad_request_rolls_back(self):
        false_claim = dict(id="bad", kind="telemetry", key=stable_id("run"), base=0,
                           data=dict(at=501, state="fired", target="band", code=None))
        with self.assertRaises(ValueError):
            self.send(self.config, false_claim)
        self.assertEqual([], self.send()["entries"])

    def test_revocation_and_secret_isolation(self):
        relay.revoke(self.db, "android-unit")
        with self.assertRaises(PermissionError):
            self.send()
        for token in self.tokens.values():
            self.assertNotIn(token.encode(), self.path.read_bytes())
        with patch("companion.vault._run") as call:
            vault.put("device_token", self.tokens["fedora"])
            self.assertNotIn(self.tokens["fedora"], str(call.call_args.args))
            self.assertEqual(self.tokens["fedora"].encode(), call.call_args.kwargs["data"])
        for url in ("http://example.invalid", "https://user@example.invalid", "https://example.invalid/?token=test"):
            with self.assertRaises(ValueError):
                endpoint(url)
        self.assertIsNone(NoRedirect().redirect_request())
