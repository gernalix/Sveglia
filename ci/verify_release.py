"""Confronta tutti i file dell'APK firmato con la build di origine e la revisione Git."""
import re
import sys
import zipfile


def verify(revision, unsigned, preview):
    if not re.fullmatch("[0-9a-f]{40}", revision):
        raise ValueError("È richiesta la revisione Git completa")
    with zipfile.ZipFile(unsigned) as source, zipfile.ZipFile(preview) as signed:
        paths = set(source.namelist())
        manifest = {"META-INF/PREVIEW.SF", "META-INF/PREVIEW.RSA", "META-INF/MANIFEST.MF"}
        output = set(signed.namelist())
        if (len(paths) != len(source.namelist()) or len(output) != len(signed.namelist())
                or paths & manifest or output not in (paths, paths | manifest)):
            raise ValueError("Contenuto ZIP diverso o nomi duplicati")
        metadata = source.read("META-INF/version-control-info.textproto").decode("utf-8")
        if re.findall(r'revision:\s*"([^"]+)"', metadata) != [revision]:
            raise ValueError("L'APK non corrisponde alla revisione Git")
        for path in sorted(paths):
            if source.read(path) != signed.read(path):
                raise ValueError("La firma ha modificato un file dell'applicazione")
        print("Revisione e contenuto dei due APK verificati", revision, len(paths), "file")


if __name__ == "__main__":
    verify(*sys.argv[1:])
