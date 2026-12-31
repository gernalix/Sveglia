"""Esercita la coda con quattro errori HTTPS e un ripristino. Nessun contatto con Telegram."""
import json
import os
import ssl
import tempfile
import threading
from contextlib import ExitStack, closing
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import patch

from companion import sync
from companion.identity import stable_id
from companion.net import request
from companion.storage import now_ms, open_db, queue, set_option
from tools.paired_acceptance import cert_pair


class OfflinePeer(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_POST(self):
        message = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        code = 200
        if self.path == "/v1/exchange":
            self.server.exchanges += 1
            if self.server.exchanges <= 4:
                code, response = 503, {}
            else:
                response = dict(v=1, cursor=0, entries=[], presence=[], more=False,
                                results=[dict(id=message["ops"][0]["id"], status="applied")])
        elif self.path == "/messages":
            self.server.receipts.append(message)
            response = {"ok": True}
        else:
            code, response = 404, {}
        data = json.dumps(response).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def exercise():
    if not __debug__:
        raise RuntimeError("Controlli Python obbligatori")
    with ExitStack() as stack:
        root = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        cert, key = cert_pair(root)
        server = stack.enter_context(HTTPServer(("127.0.0.1", 0), OfflinePeer))
        server.exchanges = 0
        server.receipts = []
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(cert, key)
        server.socket = ctx.wrap_socket(server.socket, server_side=True)
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        stack.callback(server.shutdown)
        address = "https://127.0.0.1:" + str(server.server_port)
        client = ssl.create_default_context(cafile=str(cert))
        stack.enter_context(patch("ssl._create_default_https_context", return_value=client))
        stack.enter_context(patch.dict(os.environ, {"no_proxy": "127.0.0.1"}))
        stack.enter_context(patch.object(sync.vault, "get", side_effect={
            "device_token": "fixture-peer", "bot_token": "fixture-bot", "chat_id": "fixture-recipient",
        }.__getitem__))

        def local_only(url, method, body):
            assert url == "https://api.telegram.org/botfixture-bot/sendMessage"
            assert body["protect_content"] is True and body["chat_id"] == "fixture-recipient"
            return request(address + "/messages", method, body=body)

        at = now_ms()
        path = root / "probe.sqlite"
        with closing(open_db(path)) as db, db:
            for name, value in {"endpoint": address, "device": "qa", "threshold": 3,
                                "retry": 1, "telegram": 1, "recovery": 0}.items():
                set_option(db, name, value)
            op = queue(db, "stop", stable_id("alarm", "fixture"), {"at": at}, at)
        counts = []
        for attempt in range(1, 6):
            # Riapre il file a ogni passaggio per controllare persistenza e deduplicazione.
            with closing(open_db(path)) as db:
                sync.exchange(db, at)
                assert server.exchanges == attempt
                if attempt < 5:
                    problem = db.execute("SELECT * FROM failures WHERE id=?", (op,)).fetchone()
                    assert problem["count"] == attempt and problem["code"] == "HTTP-503"
                    assert problem["next_try"] == at + 1000 * (2 ** (attempt - 1))
                    next_try = problem["next_try"]
                    assert db.execute("SELECT count(*) FROM alerts").fetchone()[0] == int(attempt == 3)
                else:
                    for table in ("alerts", "failures", "outbox"):
                        assert not db.execute("SELECT 1 FROM " + table).fetchall()
                sync.send_alert(db, at, post=local_only)
                assert not db.execute("SELECT 1 FROM alerts").fetchall()
                counts.append(len(server.receipts))
                if attempt < 5:
                    # Un controllo anticipato può inviare un heartbeat. La riprova dell'operazione resta in coda.
                    assert db.execute("SELECT next_try FROM outbox").fetchone()[0] == next_try
                    at = next_try
        assert counts == [0, 0, 1, 1, 1]
        text = server.receipts[0]["text"]
        assert "Tentativi 3 · HTTP-503" in text and "Android · stop" in text and "fixture" not in text
        return counts, text


if __name__ == "__main__":
    print("HTTPS_LOOPBACK_ALERTS", exercise()[0])
