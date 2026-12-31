"""Lettore reale escluso dalla CI. Nessun dato del vault è richiesto."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from companion import reader, vault


class ReaderTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        home = Path(tmp.name)
        path = home / ".local/bin/op-runtime-read"
        path.parent.mkdir(parents=True)
        path.touch(mode=0o700)
        self.binary = path
        self.enterContext(patch.object(Path, "home", return_value=home))
        self.exec = self.enterContext(patch.object(subprocess, "run"))

    def test_isolated_process_and_validated_fields(self):
        self.exec.return_value = subprocess.CompletedProcess([], 0, stdout=b'{"SYNTH":"sample"}')
        with patch.dict(os.environ, {"IGNORED_FOR_TEST": "unused"}):
            self.assertEqual({"SYNTH": "sample"}, reader.runtime_read("demo", "SYNTH"))
        args, opts = self.exec.call_args
        self.assertEqual(args[0], [str(self.binary), "--ref", "demo", "--field", "SYNTH"])
        self.assertEqual(45, opts["timeout"])
        self.assertTrue(opts["check"])
        self.assertNotIn("IGNORED_FOR_TEST", opts["env"])
        self.assertEqual(subprocess.PIPE, opts["stdout"])
        self.assertEqual(subprocess.PIPE, opts["stderr"])
        self.assertEqual(subprocess.DEVNULL, opts["stdin"])

    def test_rejects_bad_schema_timeout_extra_keys_and_duplicates(self):
        for result in (b'{}', b'{"a":"sample","b":"extra"}', b'{"a":42}', b'{"a":""}', b'[]', b'{"a":"1","a":"2"}'):
            self.exec.return_value = subprocess.CompletedProcess([], 0, stdout=result)
            with self.assertRaises(RuntimeError):
                reader.runtime_read("demo", "a")
        for error in (subprocess.TimeoutExpired([], 45), subprocess.CalledProcessError(77, [])):
            self.exec.side_effect = error
            with self.assertRaises(RuntimeError):
                reader.runtime_read("demo", "a")

    def test_invalid_identifiers_and_untrusted_binary(self):
        for fields in ((), ("a", "a"), ("..",), ("--bad",), ("a/b",)):
            with self.assertRaises(ValueError):
                reader.runtime_read("demo", *fields)
        self.binary.chmod(0o722)
        with self.assertRaises(RuntimeError):
            reader.runtime_read("demo", "a")
        self.exec.assert_not_called()

    def test_stores_reference_and_does_not_fall_back(self):
        with patch.object(vault, "runtime_read", return_value={"a": "sample"}), patch.object(vault, "put") as put:
            vault.provision("device_token", "demo/a")
            put.assert_called_once_with("device_token", vault.REF_PREFIX + "demo/a")
        with patch.object(vault, "runtime_read", side_effect=RuntimeError), patch.object(vault, "put") as put:
            with self.assertRaises(RuntimeError):
                vault.provision("device_token", "demo/a")
            put.assert_not_called()
        with patch.object(vault, "_run", return_value=vault.REF_PREFIX + "demo/a"), \
                patch.object(vault, "runtime_read", return_value={"a": "sample"}) as get:
            self.assertEqual("sample", vault.get("device_token"))
            get.assert_called_once_with("demo", "a")
        self.exec.assert_not_called()
