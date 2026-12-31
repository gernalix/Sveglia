"""Un solo percorso per i segreti del companion. Mai argomenti o file in chiaro."""
import re
import subprocess

from .reader import runtime_read

FIELDS = {"client_id", "client_secret", "refresh_token", "device_token", "bot_token", "chat_id"}


CONFIGURABLE = FIELDS - {"refresh_token"}
REF_PREFIX = "ae-reference-v1:"


def _attr(name):
    if name not in FIELDS and not re.fullmatch(r"cursor-[a-f0-9]{64}", name):
        raise ValueError("Credenziale sconosciuta")
    return ["application", "io.github.gernalix.sveglia", "field", name]


def _run(args, data=None, timeout=25):
    try:
        result = subprocess.run(args, input=data, capture_output=True, check=True, timeout=timeout)
        return result.stdout.decode().rstrip("\r\n")
    except (OSError, UnicodeError, subprocess.SubprocessError):
        raise RuntimeError("Credenziale indisponibile o portachiavi bloccato") from None


def get(name):
    result = _run(["secret-tool", "lookup", *_attr(name)])
    if not result:
        raise RuntimeError("Credenziale mancante")
    if name in CONFIGURABLE and result.startswith(REF_PREFIX):
        ref, field = result.removeprefix(REF_PREFIX).split("/", 1)
        return runtime_read(ref, field)[field]
    return result


def put(name, value):
    if not value or len(value) > 16384 or "\n" in value or "\r" in value:
        raise ValueError("Formato della credenziale non valido")
    _run(["secret-tool", "store", "--label=Alarms Everywhere · " + name, *_attr(name)], data=value.encode())


def forget(name):
    _run(["secret-tool", "clear", *_attr(name)])


def provision(name, reference):
    if name not in CONFIGURABLE:
        raise ValueError("Credenziale non configurabile")
    if reference.startswith("op://"):
        # Modalità autonoma scelta esplicitamente dall'utente, senza ripiego automatico.
        value = _run(["op", "read", reference], timeout=120)
        if value.startswith(REF_PREFIX):
            raise ValueError("Valore non valido")
        put(name, value)
        return
    ref, field = reference.split("/", 1)
    runtime_read(ref, field)
    put(name, REF_PREFIX + reference)
