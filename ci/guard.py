"""Controlli sui percorsi e sui privilegi. Non esporre contenuti in caso di errore."""
import pathlib
import re
import subprocess

files = subprocess.check_output(["git", "ls-files", "-z"]).decode().split("\0")
for name in filter(None, files):
    if re.search(r"(?i)(\.db(-wal|-shm)?|\.sqlite.*|\.apk|\.aab|\.pem|\.log|\.key|\.jks|\.p12|\.keystore|\.env|google-services\.json|local\.properties)$", name):
        raise SystemExit("Percorso riservato trovato nell'indice")
    if name.startswith(".github/workflows/"):
        workflow = pathlib.Path(name).read_text()
        assert "pull_request_target" not in workflow
        assert "secrets." not in workflow
        assert all(r == "ubuntu-24.04" for r in re.findall(r"runs-on: (\S+)", workflow))
        assert all(re.fullmatch(r"[a-zA-Z0-9_./-]+@[0-9a-f]{40}", a) for a in re.findall(r"uses: (\S+)", workflow))
        assert "contents: read" in workflow and ": write" not in workflow
print("Indice e permessi verificati")
