"""Installer e aggiornamento in una HOME temporanea, con interfacce di sistema isolate."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path


class PackagingTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        home = self.home = Path(tmp.name)
        self.root = home / ".local/lib/sveglia"
        self.cli = home / ".local/bin/sveglia"
        self.unit = home / ".config/systemd/user/sveglia.service"
        self.state = home / ".local/share/sveglia/sveglia.sqlite"
        self.mock = home / "tools"
        self.mock.mkdir()
        self.env = {"PATH": f"{self.mock}:/usr/bin:/bin", "HOME": str(home), "LANG": "C.UTF-8"}
        for name in ("pw-play", "pactl", "secret-tool", "systemctl"):
            path = self.mock / name
            path.write_text("#!/bin/sh\nexit 1\n")
            path.chmod(0o700)
        (self.mock / "systemctl").write_text("""#!/bin/sh
set -eu
[ "$1" = "--user" ] || exit 9
case "$2" in
    is-active) test -f "$HOME/active" ;;
    stop|disable) if [ -f "$HOME/active" ]; then unlink "$HOME/active"; fi ;;
    enable|start)
        if [ -f "$HOME/refuse-once" ]; then unlink "$HOME/refuse-once"; exit 5; fi
        touch "$HOME/active" ;;
    daemon-reload) true ;;
    *) exit 9 ;;
esac
""")
        self.install = str(Path("packaging/install.sh").resolve())

    def call(self, cmd, *args, check=True):
        return subprocess.run([cmd, *args], env=self.env, cwd=self.home, text=True, capture_output=True,
                              check=check, timeout=15)

    def test_isolated_install_update_and_retained_data(self):
        self.assertIn("SQLite ok", self.call(self.install).stdout)
        self.assertTrue((self.home / "active").is_file())
        self.assertTrue(self.unit.is_file())
        self.assertEqual(self.state.stat().st_mode & 0o777, 0o600)
        self.assertEqual(self.state.parent.stat().st_mode & 0o777, 0o700)
        first = (self.root / "current").resolve()
        self.call(self.cli, "set", "threshold", "7")
        self.call(self.cli, "test", "--after", "300")
        self.call(self.install)
        second = (self.root / "current").resolve()
        self.assertNotEqual(first, second)
        self.assertIn("scheduled", self.call(self.cli, "status").stdout)
        self.call(second / "uninstall.sh")
        self.assertFalse((self.home / "active").exists())
        self.assertFalse(os.path.lexists(self.cli))
        self.assertFalse(self.unit.exists())
        self.assertTrue(self.state.is_file())
        self.assertFalse(first.exists() or second.exists())

    def test_failed_upgrade_restores_previous_release_and_service(self):
        self.call(self.install)
        first = (self.root / "current").resolve()
        (self.home / "refuse-once").touch()
        self.assertNotEqual(0, self.call(self.install, check=False).returncode)
        self.assertEqual(first, (self.root / "current").resolve())
        self.assertTrue((self.home / "active").is_file())
        self.assertIn("SQLite ok", self.call(self.cli, "doctor").stdout)
        self.call(first / "uninstall.sh")
        self.assertFalse(self.root.exists())

    def test_foreign_installation_is_not_overwritten(self):
        self.cli.parent.mkdir(parents=True)
        self.cli.write_text("preexisting")
        self.assertNotEqual(0, self.call(self.install, check=False).returncode)
        self.assertEqual("preexisting", self.cli.read_text())
        self.assertFalse(self.unit.exists())
