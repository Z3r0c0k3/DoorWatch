"""Agent login. Use ephemeral certificates, loopback TLS and fake credentials."""

import asyncio
import ssl
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch
from urllib.parse import urlsplit

import aiohttp
from aiohttp import web
from aiohttp.test_utils import TestServer
from cryptography import x509
from cryptography.hazmat.primitives.serialization import Encoding

from doorwatch import app, login
from doorwatch.pairing import prepare_pairing

IP = "192.168.0.20"
PASSWORD = "test-only-password"
TOKEN = "test-only-session-ticket"


def public_cert(pair):
    cert = x509.load_pem_x509_certificate(pair.pem.read_bytes())
    return cert.public_bytes(Encoding.PEM).decode("ascii")


class Login(unittest.IsolatedAsyncioTestCase):
    def test_only_private_endpoints(self):
        for address in [IP, f"https://{IP}:8767/", f"ws://{IP}:8765/ws", "10.0.0.9"]:
            self.assertEqual(login.endpoint(address), IP if IP in address else address)
        for address in [
            "",
            "8.8.8.8",
            "127.0.0.1",
            "172.32.0.1",
            f"{IP}:80",
            f"https://user@{IP}",
            f"{IP}/admin",
            f"{IP}#token",
        ]:
            with self.subTest(address=address), self.assertRaises(ValueError):
                login.endpoint(address)

    async def test_password_only_sent_over_approved_tls_to_matching_ip(self):
        with tempfile.TemporaryDirectory() as tmp:
            pair = prepare_pairing(IP, Path(tmp))
            other = prepare_pairing(IP, Path(tmp) / "other")
            pem = public_cert(pair)
            calls = []

            async def receive(request):
                calls.append(await request.json())
                return web.json_response({"token": TOKEN})

            api = web.Application()
            api.router.add_post("/api/login", receive)
            server = TestServer(api)
            await server.start_server(ssl=pair.tls())
            self.addAsyncCleanup(server.close)
            fetch_cert = ssl.get_server_certificate
            post = aiohttp.ClientSession.post

            # Redirect the socket to the local fixture, keeping the requested
            # host for the real TLS identity check.
            def local_cert(addr, **kwargs):
                self.assertEqual(addr, (IP, 8767))
                return fetch_cert((server.host, server.port), **kwargs)

            def local_post(session, url, **kwargs):
                target = urlsplit(url)
                self.assertEqual(url, f"https://{target.hostname}:8767/api/login")
                self.assertFalse(kwargs["allow_redirects"])
                return post(
                    session,
                    server.make_url(target.path),
                    server_hostname=target.hostname,
                    **kwargs,
                )

            with patch.object(ssl, "get_server_certificate", local_cert):
                self.assertEqual(await asyncio.to_thread(login.inspect_server, IP), pem)
            self.assertEqual(
                login.fingerprint(pem), pair.code().split("#")[1].split(".")[0]
            )
            with patch.object(aiohttp.ClientSession, "post", local_post):
                with self.assertRaises(ValueError):
                    await login.login(IP, public_cert(other), PASSWORD)
                with self.assertRaises(ValueError):
                    await login.login("192.168.0.21", pem, PASSWORD)
                self.assertEqual(calls, [])
                self.assertEqual(await login.login(IP, pem, PASSWORD), TOKEN)
                self.assertEqual(calls, [{"password": PASSWORD, "client": "pc"}])


def inline(operation, done, failed):
    try:
        result = asyncio.run(operation)
    except ValueError as exc:
        failed(str(exc))
    else:
        done(result)


class LoginForm(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        directory = Path(tmp.name)
        self.pem = public_cert(prepare_pairing(IP, directory / "server"))
        form = self.form = app.App.__new__(app.App)
        form.agent_path = directory / "agent.toml"
        form.actions = app.Actions()
        form.config = None
        form.dirty = form.closing = False
        form.jobs = SimpleNamespace(submit=inline)
        form.login_widgets = [Mock()]
        form.login_widgets[0].instate.return_value = False
        for key in (
            "root",
            "address",
            "password",
            "saved",
            "tabs",
            "settings",
            "control",
            "space",
            "connect",
            "summarize",
        ):
            setattr(form, key, Mock())
        form.address.get.return_value = IP
        form.password.get.return_value = PASSWORD
        self.enterContext(patch.object(login, "inspect_server", return_value=self.pem))
        self.submit = self.enterContext(
            patch.object(login, "login", return_value=TOKEN)
        )
        self.confirm = self.enterContext(
            patch.object(app.messagebox, "askokcancel", return_value=True)
        )

    def test_cancel_sends_nothing(self):
        self.confirm.return_value = False
        self.form.sign_in()
        self.assertIn(login.fingerprint(self.pem), self.confirm.call_args.args[1])
        self.submit.assert_not_called()
        self.assertFalse(self.form.agent_path.exists())
        self.form.password.set.assert_called_with("")
        self.form.login_widgets[0].configure.assert_called_with(state="normal")

    def test_save_and_reload_only_session_and_public_certificate(self):
        form = self.form
        form.sign_in()
        self.submit.assert_awaited_once_with(IP, self.pem, PASSWORD)
        self.assertNotIn(PASSWORD, form.agent_path.read_text("utf-8"))
        cert = Path(form.config.ca_file)
        self.assertEqual(cert.name, f"server-{login.fingerprint(self.pem)}.pem")
        self.assertEqual(cert.read_text("ascii"), self.pem)
        self.assertEqual(form.config.url, f"wss://{IP}:8767/ws")
        self.assertEqual(form.config.token, TOKEN)
        form.connect.assert_called_once()
        form.load_connection()
        self.confirm.assert_called_once()
        self.submit.assert_awaited_once()

    def test_failed_save_preserves_previous_token_and_certificate(self):
        form = self.form
        prior = form.agent_path.with_name("previous.pem")
        prior.write_text("previous", "ascii")
        app.save_agent(
            form.agent_path,
            {
                "url": f"wss://{IP}:8767/ws",
                "token": "previous-session-ticket",
                "space": "3",
                "ca_file": str(prior),
            },
        )
        form.load_connection()
        previous = form.config
        with patch.object(app, "save_agent", side_effect=OSError):
            form.sign_in()
        self.assertEqual(previous, form.config)
        self.assertEqual(previous, app.AgentConfig.load(form.agent_path))
        self.assertEqual(prior.read_text("ascii"), "previous")
        form.connect.assert_called_once()

    def test_import_legacy_agent_file(self):
        form = self.form
        imported = form.agent_path.with_name("legacy.toml")
        imported.write_text(
            f'url = "ws://{IP}:8765/ws"\ntoken = "{TOKEN}"\nspace = 3\n', "ascii"
        )
        form.load_connection(imported)
        self.assertEqual(form.config, app.AgentConfig.load(imported))
        form.space.set.assert_called_once_with("3")
        self.submit.assert_not_called()
        self.confirm.assert_called_once()
        form.connect.assert_called_once()
