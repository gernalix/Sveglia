"""Trasporto HTTPS senza redirect né divulgazione di URL, token o risposte."""
import json
import urllib.error
import urllib.parse
import urllib.request


class RemoteError(Exception):
    def __init__(self, code: int, reason: str = "Connessione"):
        self.code = code
        super().__init__(f"{reason} ({code})")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def endpoint(value):
    parsed = urllib.parse.urlsplit(value)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username is not None
            or parsed.query or parsed.fragment or any(c.isspace() for c in value)):
        raise ValueError("È richiesto un indirizzo HTTPS senza credenziali")
    return value.rstrip("/")


def request(url, method="GET", token=None, body=None, form=None, timeout=12, extra=None):
    if not url.startswith("https://"):
        raise ValueError("Richiesto HTTPS")
    headers = {"Accept": "application/json", **(extra or {})}
    data = None
    if token:
        headers["Authorization"] = "Bearer " + token
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body, separators=(",", ":"), ensure_ascii=False).encode()
    if form is not None:
        data = urllib.parse.urlencode(form).encode()
        headers["Content-Type"] = "application/x-www-form-urlencoded"
    try:
        req = urllib.request.Request(url, data=data, method=method, headers=headers)
        with urllib.request.build_opener(NoRedirect).open(req, timeout=timeout) as response:
            result = json.loads(response.read(16 * 1024 * 1024))
            if not isinstance(result, dict):
                raise RemoteError(502, "Risposta inattesa")
            return result
    except urllib.error.HTTPError as error:
        error.close()
        raise RemoteError(error.code) from None
    except (OSError, ValueError, UnicodeError):
        raise RemoteError(0) from None
