import socket
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.request import urlopen

from doorwatch.localserver import LocalServer


class LocalTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(
            patch("doorwatch.localserver.data_dir", return_value=self.root)
        )
        self.server = LocalServer()
        self.addCleanup(self.server.stop)

    def test_new_server_does_not_overwrite_imported_pc(self):
        agent = self.root / "agent.toml"
        agent.write_text("existing")
        with self.assertRaises(ValueError):
            self.server.setup()
        self.assertEqual(agent.read_text(), "existing")

    def test_loopback_start_shutdown_and_restart(self):
        path = self.server.setup()
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        text = (
            path.read_text("utf-8")
            .replace("8765", str(port))
            .replace("source = ''", "source = 'rtsp://example.invalid/test'")
        )
        path.write_text(text, "utf-8")
        self.assertEqual(self.server.setup().read_text("utf-8"), text)
        with patch(
            "doorwatch.vision.monitor", side_effect=lambda *a, **kw: a[5](False)
        ):
            for _ in range(2):
                self.server.start()
                self.assertTrue(self.server.running)
                with urlopen(f"http://127.0.0.1:{port}/info", timeout=3) as reply:
                    self.assertEqual(reply.status, 200)
                self.server.stop()
                self.assertFalse(self.server.running)
