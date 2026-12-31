"""Flusso Google Installed App con PKCE, browser di sistema e callback loopback."""
import base64
import hashlib
import secrets
import time
import urllib.parse
import webbrowser
from http.server import BaseHTTPRequestHandler, HTTPServer

from . import vault
from .net import RemoteError, request

TOKEN_URL = "https://oauth2.googleapis.com/token"
SCOPE = ("https://www.googleapis.com/auth/calendar.calendarlist.readonly "
         "https://www.googleapis.com/auth/calendar.events.readonly")
CALENDAR_URL = "https://www.googleapis.com/calendar/v3/users/me/calendarList?maxResults=1&fields=kind"


class AuthorizationError(RuntimeError):
    """Solo messaggi fissi che la CLI può mostrare senza esporre dati del provider."""


def _authorization_code(result):
    # Un diniego può restare nel browser. In assenza di callback la causa non è osservabile.
    if not result:
        raise AuthorizationError(
            "Nessuna risposta dal browser entro 3 minuti. Controlla l'avviso di Google. "
            "Se Protezione avanzata blocca l'app, occorre la verifica di Google.")
    if result.get("denied"):
        raise AuthorizationError("Accesso a Calendar negato. Controlla le autorizzazioni mostrate da Google.")
    if not result.get("code"):
        raise AuthorizationError("Risposta di autorizzazione non valida. Nessun nuovo accesso salvato.")
    return result["code"]


def _client():
    try:
        return {key: vault.get(key) for key in ("client_id", "client_secret")}
    except RuntimeError:
        raise AuthorizationError("Client Google Desktop non configurato o portachiavi bloccato.") from None


def _token(response):
    token = response.get("access_token")
    if (not isinstance(token, str) or not token or any(ch.isspace() for ch in token)
            or str(response.get("token_type", "")).lower() != "bearer"):
        raise AuthorizationError("Google non ha restituito un accesso valido.")
    # Il server può omettere scope quando coincide con la richiesta (RFC 6749, 5.1).
    granted = response.get("scope", SCOPE)
    if not isinstance(granted, str) or set(SCOPE.split()) != set(granted.split()):
        raise AuthorizationError("Riesegui sveglia oauth e consenti solo la lettura di calendari ed eventi.")
    return token


def access():
    client = _client()
    try:
        refresh = vault.get("refresh_token")
    except RuntimeError:
        raise AuthorizationError("Sblocca il portachiavi o completa il consenso con sveglia oauth.") from None
    response = request(TOKEN_URL, "POST", form={
        **client, "grant_type": "refresh_token", "refresh_token": refresh
    })
    return _token(response)


def _probe(token):
    # Controllo dell'API senza scaricare voci, indirizzi, nomi o eventi.
    try:
        result = request(CALENDAR_URL, token=token)
    except RemoteError as error:
        if error.code == 403:
            raise AuthorizationError("Verifica Calendar API, permessi e quota del progetto Google Cloud.") from None
        raise
    if result.get("kind") != "calendar#calendarList":
        raise AuthorizationError("Risposta Calendar inattesa. Controlla il servizio Google.")


def check_access():
    _probe(access())


def authorize():
    client = _client()
    verifier = secrets.token_urlsafe(64)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
    state = secrets.token_urlsafe(32)
    result = {}

    class Callback(BaseHTTPRequestHandler):
        timeout = 4

        def log_message(self, *args):
            pass

        def do_GET(self):
            try:
                path = urllib.parse.urlsplit(self.path)
                fields = urllib.parse.parse_qs(path.query, keep_blank_values=True, max_num_fields=24)
            except ValueError:
                self.send_error(400)
                return
            if (self.headers.get_all("Host") != [self.expected_host] or path.scheme or path.netloc
                    or path.path != "/" or fields.get("state") != [state]):
                self.send_error(400)
                return
            codes = fields.get("code", [])
            result["denied"] = "error" in fields and "code" not in fields
            result["code"] = codes[0] if len(codes) == 1 and "error" not in fields else None
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Referrer-Policy", "no-referrer")
            self.end_headers()
            self.wfile.write(b"Torna al terminale per verificare l'esito. Puoi chiudere la scheda.")

    with HTTPServer(("127.0.0.1", 0), Callback) as server:
        Callback.expected_host = f"127.0.0.1:{server.server_port}"
        redirect = f"http://{Callback.expected_host}/"
        url = "https://accounts.google.com/o/oauth2/v2/auth?" + urllib.parse.urlencode({
            "client_id": client["client_id"], "redirect_uri": redirect, "response_type": "code",
            "state": state, "access_type": "offline", "scope": SCOPE, "prompt": "consent",
            "code_challenge": challenge, "code_challenge_method": "S256",
        })
        if not webbrowser.open(url, new=0, autoraise=False):
            raise AuthorizationError("Browser di sistema non disponibile. Apri una sessione grafica su Fedora.")
        server.timeout = 2
        expiry = time.monotonic() + 180
        try:
            while not result and time.monotonic() < expiry:
                server.handle_request()
        except KeyboardInterrupt:
            raise AuthorizationError("Attesa interrotta. Nessun nuovo accesso salvato.") from None
    code = _authorization_code(result)
    response = request(TOKEN_URL, "POST", form={
        **client, "grant_type": "authorization_code", "code": code,
        "code_verifier": verifier, "redirect_uri": redirect,
    })
    token = _token(response)
    refresh = response.get("refresh_token")
    if not isinstance(refresh, str) or not refresh or any(ch.isspace() for ch in refresh):
        raise AuthorizationError("Google non ha concesso l'accesso offline. Ripeti il consenso.")
    _probe(token)
    vault.put("refresh_token", refresh)
