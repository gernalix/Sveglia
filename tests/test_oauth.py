"""Callback TCP reale su loopback. Browser, credenziali e Google sono simulati."""
import base64
import hashlib
import http.client
import io
import json
import tempfile
import unittest
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from contextlib import redirect_stderr, redirect_stdout
from functools import partial
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, call, patch

from companion import __main__ as cli
from companion import oauth, sync
from companion.google import Calendar, Feed, parse_occurrence
from companion.net import RemoteError
from companion.storage import apply_config, open_db


class OAuthTests(unittest.TestCase):
    def setUp(self):
        self.store = {"client_id": "test-client", "client_secret": "fixture",
                      "refresh_token": "old-test-value"}
        self.get = self.enterContext(patch.object(oauth.vault, "get", side_effect=self.store.__getitem__))
        self.put = self.enterContext(patch.object(oauth.vault, "put"))
        self.http = self.enterContext(patch.object(oauth, "request"))
        self.pool = self.enterContext(ThreadPoolExecutor(max_workers=1))
        self.browser = self.enterContext(patch.object(oauth.webbrowser, "open", side_effect=self.open_browser))
        self.reply = {"access_token": "test-access", "token_type": "Bearer", "refresh_token": "test-offline",
                      "scope": oauth.SCOPE}
        self.api = {"kind": "calendar#calendarList"}
        self.query = "code=test-choice"

    def open_browser(self, url, **kwargs):
        auth = urllib.parse.urlsplit(url)
        self.assertEqual((auth.scheme, auth.netloc, auth.path),
                         ("https", "accounts.google.com", "/o/oauth2/v2/auth"))
        fields = urllib.parse.parse_qs(auth.query)
        self.assertEqual(["test-client"], fields["client_id"])
        self.assertEqual(["code"], fields["response_type"])
        self.assertEqual(["consent"], fields["prompt"])
        self.assertEqual(["offline"], fields["access_type"])
        self.assertEqual(["S256"], fields["code_challenge_method"])
        self.assertNotIn("client_secret", fields)
        self.assertNotIn("code_verifier", fields)
        self.assertEqual(["https://www.googleapis.com/auth/calendar.calendarlist.readonly",
                          "https://www.googleapis.com/auth/calendar.events.readonly"], fields["scope"][0].split())
        self.auth = fields
        url = urllib.parse.urlsplit(fields["redirect_uri"][0])
        self.assertEqual(("http", "127.0.0.1", "/"), (url.scheme, url.hostname, url.path))
        self.assertGreater(url.port, 0)
        self.callback = self.pool.submit(self.send, url, fields["state"][0])
        return True

    def send(self, url, state):
        def get(path, status, **headers):
            conn = http.client.HTTPConnection(url.hostname, url.port, timeout=5)
            try:
                conn.request("GET", path, headers=headers)
                response = conn.getresponse()
                body = response.read()
                self.assertEqual(status, response.status)
                if status == 200:
                    self.assertEqual("no-store", response.headers["Cache-Control"])
                    self.assertEqual("no-referrer", response.headers["Referrer-Policy"])
                self.assertNotIn(state.encode(), body)
                self.assertNotIn(b"test-choice", body)
            finally:
                conn.close()
        query = "/?state=" + state + "&" + self.query
        get("/favicon.ico", 400)
        get("/?state=wrong&code=test-choice", 400)
        get(query, 400, Host="example.invalid")
        get(query + "&state=" + state, 400)
        get(query, 200)

    def test_consent_pkce_and_minimal_live_probe_before_write(self):
        self.http.side_effect = [self.reply, self.api]
        oauth.authorize()
        self.callback.result(timeout=5)
        exchange, check = self.http.call_args_list
        self.assertEqual((oauth.TOKEN_URL, "POST"), exchange.args)
        form = exchange.kwargs["form"]
        verifier = form.pop("code_verifier")
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
        self.assertEqual([challenge], self.auth["code_challenge"])
        self.assertEqual({"client_id": "test-client", "client_secret": "fixture",
                          "redirect_uri": self.auth["redirect_uri"][0], "grant_type": "authorization_code",
                          "code": "test-choice"}, form)
        self.assertEqual(call(oauth.CALENDAR_URL, token="test-access"), check)
        self.put.assert_called_once_with("refresh_token", "test-offline")

    def test_cancelled_or_ambiguous_callback_preserves_previous_access(self):
        for self.query in ("error=access_denied", "code=first&code=second", "code=first&error=access_denied"):
            with self.subTest(reply=self.query), self.assertRaises(oauth.AuthorizationError):
                oauth.authorize()
            self.callback.result(timeout=5)
        self.http.assert_not_called()
        self.put.assert_not_called()

    def test_denial_and_malformed_reply_are_distinct_and_never_echo_provider_details(self):
        for self.query, expected in (("error=access_denied&error_description=private-detail", "negato"),
                                     ("code=x&error=private-detail", "non valida"),
                                     ("code=private-detail&code=duplicate", "non valida")):
            with self.subTest(expected=expected), self.assertRaises(oauth.AuthorizationError) as caught:
                oauth.authorize()
            self.callback.result(timeout=5)
            self.assertIn(expected, str(caught.exception))
            self.assertNotIn("private-detail", str(caught.exception))
        self.http.assert_not_called()
        self.put.assert_not_called()

    def test_interrupt_stops_listener_without_exchanging_or_saving_tokens(self):
        self.browser.side_effect = None
        self.browser.return_value = True
        with patch.object(oauth.HTTPServer, "handle_request", side_effect=KeyboardInterrupt):
            with self.assertRaisesRegex(oauth.AuthorizationError, "Attesa interrotta"):
                oauth.authorize()
        self.http.assert_not_called()
        self.put.assert_not_called()

    def test_incomplete_consent_or_calendar_failure_never_replaces_previous_token(self):
        for change in ({"scope": oauth.SCOPE.split()[0]}, {"scope": None}, {"access_token": ""},
                       {"refresh_token": None}, {"token_type": "unknown"}):
            self.http.side_effect = [{**self.reply, **change}]
            with self.subTest(change=change), self.assertRaises(oauth.AuthorizationError):
                oauth.authorize()
            self.callback.result(timeout=5)
        for failure in (RemoteError(403), {"kind": "not-a-calendar-list"}, RemoteError(503)):
            self.http.side_effect = [self.reply, failure]
            with self.subTest(failure=failure), self.assertRaises((oauth.AuthorizationError, RemoteError)):
                oauth.authorize()
            self.callback.result(timeout=5)
        self.put.assert_not_called()

    def test_refresh_command_requests_only_calendar_list_kind(self):
        self.http.side_effect = [{"token_type": "bearer", "access_token": "test-renewed"}, self.api]
        out = io.StringIO()
        with redirect_stdout(out), redirect_stderr(out):
            cli.command(None, SimpleNamespace(cmd="oauth-check"))
        self.assertEqual("Accesso Google rinnovato. Calendar API ha risposto.", out.getvalue().strip())
        self.assertEqual([
            call(oauth.TOKEN_URL, "POST", form={"client_id": "test-client", "client_secret": "fixture",
                                               "grant_type": "refresh_token", "refresh_token": "old-test-value"}),
            call("https://www.googleapis.com/calendar/v3/users/me/calendarList?maxResults=1&fields=kind",
                 token="test-renewed")
        ], self.http.call_args_list)
        self.put.assert_not_called()

    def test_write_permission_never_replaces_read_only_grant(self):
        events_write = "https://www.googleapis.com/auth/calendar.events"
        for granted in (oauth.SCOPE.split()[0] + " " + events_write, oauth.SCOPE + " " + events_write):
            self.http.side_effect = [{**self.reply, "scope": granted}]
            with self.subTest(granted=granted), self.assertRaises(oauth.AuthorizationError):
                oauth.authorize()
            self.callback.result(timeout=5)
        self.assertTrue(all(c.args[0] == oauth.TOKEN_URL for c in self.http.call_args_list))
        self.put.assert_not_called()

    def test_refresh_rejects_excess_scope_but_accepts_any_order(self):
        self.http.side_effect = [{**self.reply, "scope": oauth.SCOPE + " https://www.googleapis.com/auth/calendar"},
                                 {**self.reply, "scope": " ".join(reversed(oauth.SCOPE.split()))}, self.api]
        with self.assertRaises(oauth.AuthorizationError):
            oauth.check_access()
        self.assertEqual(self.http.call_count, 1)
        oauth.check_access()
        self.assertEqual(self.http.call_args_list[-1], call(oauth.CALENDAR_URL, token="test-access"))
        self.put.assert_not_called()

    def test_cli_explains_local_storage_before_opening_browser(self):
        out = io.StringIO()
        with redirect_stdout(out), patch.object(oauth, "authorize", side_effect=oauth.AuthorizationError):
            with self.assertRaises(oauth.AuthorizationError):
                cli.command(None, SimpleNamespace(cmd="oauth"))
        self.assertIn("calendari scelti", out.getvalue())
        self.assertIn("offline", out.getvalue())
        self.assertIn("/docs/PRIVACY.md", out.getvalue())
        self.assertNotIn("salvato", out.getvalue())

    def test_missing_client_stops_before_launch(self):
        self.get.side_effect = ["test-client", RuntimeError("private-detail")]
        with self.assertRaises(oauth.AuthorizationError) as caught:
            oauth.authorize()
        self.assertNotIn("private-detail", str(caught.exception))
        self.browser.assert_not_called()
        self.http.assert_not_called()
        self.put.assert_not_called()

    def test_timeout_and_unavailable_browser_leave_existing_consent_intact(self):
        self.browser.side_effect = [False, True]
        with self.assertRaises(oauth.AuthorizationError):
            oauth.authorize()
        with patch.object(oauth, "time") as clock, self.assertRaisesRegex(
                oauth.AuthorizationError, "Nessuna risposta dal browser.*Se Protezione avanzata"):
            clock.monotonic.side_effect = [10, 191]
            oauth.authorize()
        self.http.assert_not_called()
        self.put.assert_not_called()

    def test_refresh_rejection_is_not_reported_as_success(self):
        self.http.side_effect = [RemoteError(401)]
        out = io.StringIO()
        with redirect_stdout(out), self.assertRaises(RemoteError):
            cli.command(None, SimpleNamespace(cmd="oauth-check"))
        self.assertEqual("", out.getvalue())
        self.put.assert_not_called()

    def test_read_only_grant_selects_one_calendar_and_reconciles_series_offline(self):
        temp = self.enterContext(tempfile.TemporaryDirectory())
        db = open_db(Path(temp) / "calendar.sqlite")
        self.addCleanup(db.close)
        event = json.loads(Path("fixtures/event.json").read_text())
        rule = json.loads(Path("fixtures/rule.json").read_text())
        start = parse_occurrence(Calendar("chosen", "Test", "Europe/Rome", False), event).start
        at = start - 3 * 3600000
        with db:
            apply_config(db, "rule:rule-test", 1, rule)
        master = {"id": event["recurringEventId"], "etag": "series-one"}
        moved = dict(event, start={"dateTime": "2026-03-30T10:30:00+02:00", "timeZone": "Europe/Rome"})
        deleted = {"id": event["id"], "status": "cancelled"}
        feed = Mock(side_effect=[
            {"items": [{"id": name, "timeZone": "Europe/Rome", "accessRole": "reader"}
                       for name in ("chosen", "other")]},
            {"items": [event], "nextSyncToken": "synthetic-cursor-1"}, master,
            {"items": [moved], "nextSyncToken": "synthetic-cursor-2"}, master,
            {"items": [deleted], "nextSyncToken": "synthetic-cursor-3"},
        ])
        for module in (cli, sync):
            self.enterContext(patch.object(module, "Feed", partial(Feed, fetch=feed)))
        self.put.side_effect = self.store.__setitem__
        self.http.side_effect = [self.reply, self.api] + [self.reply] * 3 + [RemoteError(401), self.reply]
        oauth.authorize()
        self.callback.result(timeout=5)
        self.assertEqual("test-offline", self.store["refresh_token"])
        cli.select_calendars(db, [1])
        self.assertEqual(["chosen"], [r[0] for r in db.execute("SELECT id FROM calendars")])
        sync.sync_calendars(db, at)
        first = db.execute("SELECT * FROM schedule").fetchone()
        self.assertEqual(start - 2 * 3600000, first["due"])
        sync.sync_calendars(db, at + 1000)
        second = db.execute("SELECT * FROM schedule").fetchone()
        self.assertEqual(first["alarm"], second["alarm"])
        self.assertNotEqual(first["run"], second["run"])
        self.assertEqual(first["due"] + 1800000, second["due"])
        sync.sync_calendars(db, at + 2000)
        self.assertEqual("HTTP-401", db.execute("SELECT code FROM failures").fetchone()[0])
        self.assertEqual(second["run"], db.execute("SELECT run FROM schedule").fetchone()[0])
        sync.sync_calendars(db, at + 3000)
        self.assertEqual(5, feed.call_count)
        sync.sync_calendars(db, at + 7000)
        self.assertFalse(db.execute("SELECT * FROM schedule").fetchall())
        self.assertFalse(db.execute("SELECT * FROM failures").fetchall())
        self.assertEqual(6, feed.call_count)
        for request in feed.call_args_list:
            self.assertEqual(1, len(request.args))
            self.assertEqual({"token": "test-access"}, request.kwargs)
            self.assertNotIn("/calendars/other/", request.args[0])
        self.assertIn("syncToken=synthetic-cursor-1", feed.call_args_list[3].args[0])
        self.assertIn("syncToken=synthetic-cursor-2", feed.call_args_list[5].args[0])
        for request in self.http.call_args_list[2:]:
            self.assertEqual("test-offline", request.kwargs["form"]["refresh_token"])
        sql = "\n".join(db.iterdump())
        for marker in ("synthetic-cursor-", "test-access", "test-offline", "test-choice", "test-client"):
            self.assertNotIn(marker, sql)
        self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())
