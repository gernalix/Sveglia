"""Solo CI. Una chiave temporanea per APK di anteprima senza permessi di debug."""
import hashlib
import os
import secrets
import sys
import tempfile
from pathlib import Path

from tools.sign_android import digest, run, sign


def main():
    if os.getenv("GITHUB_ACTIONS") != "true":
        raise RuntimeError("Firma di anteprima riservata alla CI")
    signer = Path(sys.argv[1]).resolve()
    unsigned = Path("dist/AlarmsEverywhere-unsigned.apk")
    target = Path("dist/AlarmsEverywhere-preview.apk")
    keytool = Path(os.environ["JAVA_HOME"]) / "bin/keytool"
    os.umask(0o077)
    with tempfile.TemporaryDirectory(dir=os.environ["RUNNER_TEMP"]) as folder:
        store = Path(folder) / "transient.p12"
        credential = secrets.token_urlsafe(36)
        password = ((credential + "\n") * 2).encode()
        run([keytool, "-genkeypair", "-noprompt", "-keystore", store, "-storetype", "PKCS12",
             "-alias", "preview", "-dname", "CN=Alarms Everywhere Preview",
             "-keyalg", "RSA", "-keysize", "3072", "-validity", "3650"], password)
        cert = run([keytool, "-exportcert", "-keystore", store, "-alias", "preview"], password)
        expected = hashlib.sha256(cert).hexdigest()
        sign(signer, unsigned, target, store, "preview", credential, expected, digest(unsigned))
        badging = run([signer.parent / "aapt2", "dump", "badging", target])
        assert b"application-debuggable" not in badging
        assert b"package: name='io.github.gernalix.sveglia'" in badging
        print("Certificato temporaneo di anteprima SHA-256", expected)


if __name__ == "__main__":
    main()
