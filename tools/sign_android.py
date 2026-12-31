"""Firma privata con password da lettore 1Password e verifica vincolante del certificato."""
import argparse
import hashlib
import os
import re
import stat
import subprocess
import tempfile
from pathlib import Path

from companion.reader import runtime_read


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def run(args, data=None):
    try:
        # Non trasferire al firmatario credenziali, preferenze Java o opzioni di debug ereditate.
        env = {k: os.environ[k] for k in ("JAVA_HOME", "HOME", "LANG") if k in os.environ}
        env["PATH"] = "/usr/bin:/bin"
        return subprocess.run(args, input=data, capture_output=True, check=True, timeout=90, env=env).stdout
    except (OSError, subprocess.SubprocessError):
        raise RuntimeError("Firma o verifica non riuscita") from None


def sign(signer, unsigned, output, store, alias, password, expected_cert, expected_digest):
    if (not signer.is_absolute() or not signer.is_file() or not os.access(signer, os.X_OK)
            or not re.fullmatch(r"[a-zA-Z0-9._-]{1,128}", alias)
            or not re.fullmatch("[a-f0-9]{64}", expected_cert) or digest(unsigned) != expected_digest
            or output.exists() or output.is_symlink() or store.is_symlink()):
        raise ValueError("Percorso, origine, impronta o destinazione non valida")
    info = store.stat()
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise ValueError("Il keystore deve essere privato e di proprietà dell'utente")
    if len(password) < 6 or any(c in password for c in "\0\r\n"):
        raise ValueError("Password non valida")
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        result = Path(tmp) / "signed.apk"
        run([signer, "sign", "--ks", store, "--ks-key-alias", alias, "--ks-pass", "stdin",
             "--key-pass", "stdin", "--v4-signing-enabled", "false", "--out", result, unsigned],
            ((password + "\n") * 2).encode("utf-8"))
        certs = run([signer, "verify", "--print-certs", result]).decode()
        found = re.findall(r"certificate SHA-256 digest: ([a-f0-9]{64})", certs)
        if set(found) != {expected_cert}:
            raise ValueError("Certificato diverso dall'impronta prevista")
        result.chmod(0o600)
        os.link(result, output)
    return digest(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apksigner", type=Path, required=True)
    parser.add_argument("--keystore", type=Path, required=True)
    parser.add_argument("--alias", required=True)
    parser.add_argument("--ref", required=True, help="Nome del riferimento autorizzato nel lettore")
    parser.add_argument("--field", required=True)
    parser.add_argument("--certificate-sha256", required=True)
    parser.add_argument("--input-sha256", required=True)
    parser.add_argument("unsigned", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    os.umask(0o077)
    if digest(args.unsigned) != args.input_sha256:
        parser.error("Hash del file sorgente non corrispondente")
    try:
        password = runtime_read(args.ref, args.field)[args.field]
        value = sign(args.apksigner, args.unsigned, args.output, args.keystore, args.alias, password,
                     args.certificate_sha256.lower().replace(":", ""), args.input_sha256)
    except (OSError, ValueError, RuntimeError):
        parser.error("Firma non completata. Verifica file, autorizzazioni e impronte.")
    print(value, args.output.name)


if __name__ == "__main__":
    main()
