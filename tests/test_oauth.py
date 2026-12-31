"""Callback TCP reale su loopback. Browser, credenziali e Google sono simulati."""
import base64
import hashlib
import http.client
import io
import unittest
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from contextlib import redirect_stderr, redirect_stdout
from types import SimpleNamespace
from unittest.mock import call, patch

from companion import __main__ as cli
from companion import oauth
from companion.net import RemoteError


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
        with patch.object(oauth, "time") as clock, self.assertRaises(oauth.AuthorizationError):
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
