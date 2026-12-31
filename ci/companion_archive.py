"""Archivio riproducibile con soli sorgenti Python, unità e documentazione selezionata."""
import gzip
import hashlib
import io
import tarfile
from pathlib import Path

files = sorted([*Path("companion").glob("*.py"), *Path("packaging").glob("*"),
                Path("LICENSE"), Path("NOTICE"), Path("docs/FEDORA.md"), Path("docs/CREDENZIALI.md"),
                Path("docs/RELAY.md"), Path("docs/ARCHITETTURA.md"), Path("docs/PRIVACY.md")])
target = Path("dist/AlarmsEverywhere-Fedora.tar.gz")
target.parent.mkdir(exist_ok=True)
with target.open("wb") as stream, gzip.GzipFile(filename="", mode="wb", fileobj=stream, mtime=0) as zipped:
    with tarfile.open(fileobj=zipped, mode="w") as archive:
        for path in files:
            assert path.is_file() and not path.is_symlink()
            data = path.read_bytes()
            info = tarfile.TarInfo("AlarmsEverywhere/" + path.as_posix())
            info.size = len(data)
            info.mode = 0o755 if path.name in ("sveglia", "install.sh", "uninstall.sh") else 0o644
            archive.addfile(info, io.BytesIO(data))
with tarfile.open(target) as packed:
    assert len(packed.getmembers()) == len(files)
    for path in files:
        assert packed.extractfile("AlarmsEverywhere/" + path.as_posix()).read() == path.read_bytes()
print(hashlib.sha256(target.read_bytes()).hexdigest(), target.name)
