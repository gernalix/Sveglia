"""Relay TLS effettivo su loopback con certificato effimero e soli dati sintetici."""
import json
import secrets
import ssl
import subprocess
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from contextlib import closing
from pathlib import Path

from companion import relay
from companion.identity import stable_id


class HttpsTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        folder = Path(tmp.name)
        cert = str(folder / "test.crt")
        key = str(folder / "test.key")
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1",
                        "-keyout", key, "-out", cert], capture_output=True, check=True)
        self.server = relay.RelayServer(("127.0.0.1", 0), relay.Handler)
        self.server.database = folder / "test.db"
        relay.initialize(self.server.database)
        self.tokens = {role: secrets.token_urlsafe(32) for role in ("android", "fedora")}
        with closing(relay.connect(self.server.database)) as db:
            for role, token in self.tokens.items():
                relay.enroll(db, role, role, token)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(cert, key)
        self.server.socket = ctx.wrap_socket(self.server.socket, server_side=True)
        self.context = ssl.create_default_context(cafile=cert)
        thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def send(self, role, ops, *, token=None):
        data = dict(v=1, role=role, device=role, cursor=0, ops=ops)
        req = urllib.request.Request(
            f"https://127.0.0.1:{self.server.server_port}/v1/exchange",
            data=json.dumps(data).encode(), method="POST",
            headers={"Authorization": "Bearer " + (token or self.tokens[role]), "Content-Type": "application/json"},
        )
        with urllib.request.urlopen(req, timeout=5, context=self.context) as response:
            self.assertEqual("no-store", response.headers["Cache-Control"])
            return json.load(response)

    def test_https_authenticated_stop(self):
        run = stable_id("run-test")
        stop = dict(id="test-stop", kind="stop", key=run, base=0, data={"at": 1234567})
        with self.assertRaises(urllib.error.HTTPError) as err:
            self.send("android", [stop], token=self.tokens["fedora"])
        with closing(err.exception):
            self.assertEqual(401, err.exception.code)
        self.send("android", [stop])
        self.send("android", [stop])
        queue = self.send("fedora", [])
        self.assertEqual(1, len(queue["entries"]))
        self.assertEqual(run, queue["entries"][0]["key"])
        with closing(relay.connect(self.server.database)) as db:
            relay.revoke(db, "fedora")
        with self.assertRaises(urllib.error.HTTPError) as err:
            self.send("fedora", [])
        with closing(err.exception):
            self.assertEqual(401, err.exception.code)
