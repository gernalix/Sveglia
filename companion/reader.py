"""Lettore 1Password facoltativo per un host autorizzato, contratto v1."""
import json
import os
import re
import stat
import subprocess
from pathlib import Path


def _unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Campi duplicati")
    return result


def _name(value):
    return isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}", value)


def runtime_read(reference, *fields):
    """Esegue soltanto il lettore utente. Nessun fallback in caso di rifiuto o timeout."""
    if not _name(reference) or not fields or not all(_name(f) for f in fields) or len(set(fields)) != len(fields):
        raise ValueError("Riferimento o campi non validi")
    binary = Path.home() / ".local/bin/op-runtime-read"
    try:
        info = binary.stat()
        if (not stat.S_ISREG(info.st_mode) or info.st_uid not in (0, os.getuid())
                or info.st_mode & 0o022 or not os.access(binary, os.X_OK)):
            raise ValueError
        env = {name: os.environ[name] for name in (
            "HOME", "USER", "LANG", "DBUS_SESSION_BUS_ADDRESS", "XDG_RUNTIME_DIR", "XDG_CONFIG_HOME"
        ) if name in os.environ}
        env["PATH"] = "/usr/local/bin:/usr/bin:/bin"
        args = [str(binary), "--ref", reference]
        for field in fields:
            args.extend(["--field", field])
        result = subprocess.run(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, timeout=45, check=True, env=env)
        if not result.stdout or len(result.stdout) > 1024 * 1024:
            raise ValueError
        data = json.loads(result.stdout.decode("utf-8"), object_pairs_hook=_unique)
        if not isinstance(data, dict) or set(data) != set(fields):
            raise ValueError
        if not all(isinstance(v, str) and v and not any(c in v for c in "\r\n\0") for v in data.values()):
            raise ValueError
        return data
    except (OSError, ValueError, RecursionError, subprocess.SubprocessError):
        raise RuntimeError("Lettore 1Password non disponibile o selezione non autorizzata") from None
