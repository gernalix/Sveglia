"""Verifica il companion in un container Fedora 44 con sola uscita virtuale."""
import os
import shutil
import subprocess
import tempfile
from pathlib import Path


def main():
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        # Non montare il checkout, .git, la HOME dell'host o i socket della sua sessione.
        for pattern in ("companion/*.py", "fixtures/*.json", "tests/*.py", "packaging/*", "tools/*.py",
                        "ci/pipewire.sh", "ci/pipewire_check.py", "NOTICE", "LICENSE"):
            for path in Path(".").glob(pattern):
                if not path.is_file() or path.is_symlink():
                    raise ValueError("Percorso di test inatteso")
                dest = root / path
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(path, dest)
                dest.chmod(0o755 if os.access(path, os.X_OK) else 0o644)
        for directory in root.iterdir():
            if directory.is_dir():
                directory.chmod(0o755)
        root.chmod(0o755)
        subprocess.run(["docker", "run", "--rm", "--init", "--read-only", "--network=none",
                        "--security-opt=no-new-privileges", "--cap-drop=ALL", "--pids-limit=160", "--memory=1g",
                        "--tmpfs=/tmp:rw,mode=1777,nosuid,nodev,exec,size=256m",
                        "--mount", f"type=bind,source={root},target=/src,readonly",
                        "ae-fedora-qa:44"], timeout=180, check=True)


if __name__ == "__main__":
    main()
