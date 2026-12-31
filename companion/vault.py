"""Un solo percorso per i segreti del companion. Mai argomenti o file in chiaro."""
import re
import subprocess

FIELDS = {"client_id", "client_secret", "refresh_token", "device_token", "bot_token", "chat_id"}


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
    return result


def put(name, value):
    if not value or len(value) > 16384 or "\n" in value or "\r" in value:
        raise ValueError("Formato della credenziale non valido")
    _run(["secret-tool", "store", "--label=Alarms Everywhere · " + name, *_attr(name)], data=value.encode())


def forget(name):
    _run(["secret-tool", "clear", *_attr(name)])


def provision(name, reference):
    if name == "refresh_token" or not reference.startswith("op://"):
        raise ValueError("Usa un riferimento 1Password valido per una credenziale configurabile")
    put(name, _run(["op", "read", reference], timeout=120))
