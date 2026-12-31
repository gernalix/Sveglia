"""Verifica ID, runner e firmatari di ciascun binomio app/test sul runner Android."""
import re
import subprocess
import sys
from pathlib import Path


def check_pair(build_tools, package, app, tests):
    def public_output(tool, *args):
        return subprocess.check_output([build_tools / tool, *args], text=True, timeout=90)

    def verify(path, expected):
        value = public_output("apksigner", "verify", "--print-certs", path)
        certificates = re.findall(r"certificate SHA-256 digest: ([a-f0-9]{64})", value)
        assert len(certificates) == 1
        manifest = public_output("aapt2", "dump", "badging", path)
        assert f"package: name='{expected}'" in manifest
        return certificates[0]

    assert verify(app, package) == verify(tests, package + ".test")
    output = public_output("aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", tests)
    assert "androidx.test.runner.AndroidJUnitRunner" in output
    assert any("targetPackage" in line and f'"{package}"' in line for line in output.splitlines())
    print("Coppia verificata", package)


if __name__ == "__main__":
    check_pair(Path(sys.argv[1]), *sys.argv[2:])
