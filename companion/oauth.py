"""Flusso Google Installed App con PKCE, browser di sistema e callback loopback."""
import base64
import hashlib
import secrets
import time
import urllib.parse
import webbrowser
from http.server import BaseHTTPRequestHandler, HTTPServer

from . import vault
from .net import request

TOKEN_URL = "https://oauth2.googleapis.com/token"
SCOPE = "https://www.googleapis.com/auth/calendar.calendarlist.readonly https://www.googleapis.com/auth/calendar.events"


def exchange(**params):
    return request(TOKEN_URL, "POST", form={
        "client_id": vault.get("client_id"), "client_secret": vault.get("client_secret"), **params
    })


def access():
    return exchange(grant_type="refresh_token", refresh_token=vault.get("refresh_token"))["access_token"]


def authorize():
    verifier = secrets.token_urlsafe(64)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
    state = secrets.token_urlsafe(32)
    result = {}

    class Callback(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            path = urllib.parse.urlsplit(self.path)
            fields = urllib.parse.parse_qs(path.query)
            if path.path != "/" or fields.get("state") != [state]:
                self.send_error(400)
                return
            result["code"] = fields.get("code", [None])[0]
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Referrer-Policy", "no-referrer")
            self.end_headers()
            self.wfile.write(b"Torna al terminale per verificare l'esito. Puoi chiudere la scheda.")

    with HTTPServer(("127.0.0.1", 0), Callback) as server:
        redirect = f"http://127.0.0.1:{server.server_port}/"
        url = "https://accounts.google.com/o/oauth2/v2/auth?" + urllib.parse.urlencode({
            "client_id": vault.get("client_id"), "redirect_uri": redirect, "response_type": "code",
            "state": state, "access_type": "offline", "scope": SCOPE, "prompt": "consent",
            "code_challenge": challenge, "code_challenge_method": "S256",
        })
        if not webbrowser.open(url, new=0, autoraise=False):
            raise RuntimeError("Browser di sistema non disponibile")
        server.timeout = 2
        expiry = time.monotonic() + 180
        while not result and time.monotonic() < expiry:
            server.handle_request()
    if not result.get("code"):
        raise RuntimeError("Autorizzazione annullata o scaduta")
    response = exchange(grant_type="authorization_code", code=result["code"],
                        code_verifier=verifier, redirect_uri=redirect)
    vault.put("refresh_token", response["refresh_token"])
