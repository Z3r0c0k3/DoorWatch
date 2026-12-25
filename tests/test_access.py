"""Exercise the shared login over a real ephemeral TLS listener, without live settings."""

import asyncio
import io
import json
import secrets
import tempfile
import time
import unittest
from contextlib import redirect_stdout
from functools import cache
from pathlib import Path
from unittest.mock import patch

import aiohttp
from aiohttp.test_utils import TestClient, TestServer

from doorwatch import access
from doorwatch.config import ServerConfig
from doorwatch.pairing import Pairing, prepare_pairing
from doorwatch.server import Door, front_app

REPORT = {"registered": False, "present": None}


class AccessTests(unittest.IsolatedAsyncioTestCase):
    @classmethod
    def setUpClass(cls):
        # Exercise real scrypt but do not repeat the same expensive derivation
        # for every HTTP request. Each test still gets its own session storage.
        cls.enterClassContext(patch.object(access, "_derive", cache(access._derive)))
        cls.password = "새 비밀번호 " + secrets.token_urlsafe(18)
        with tempfile.TemporaryDirectory() as tmp:
            access.configure(Path(tmp), cls.password)
            cls.record = Path(tmp, "access.json").read_bytes()

    async def asyncSetUp(self):
        self.runtime = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (self.runtime / "access.json").write_bytes(self.record)
        self.config = ServerConfig("", secrets.token_urlsafe(24))
        self.pair = prepare_pairing("192.168.0.15", self.runtime)
        digest = self.pair.code().split("#")[1].split(".")[0]
        self.pin = aiohttp.Fingerprint(bytes.fromhex(digest))
        await self.start()

    async def start(self):
        self.door = Door(self.config, runtime=self.runtime)
        server = TestServer(front_app(self.door, self.pair.token))
        self.client = TestClient(server)
        self.addAsyncCleanup(self.client.close)
        await server.start_server(ssl=self.pair.tls())
        self.origin = str(server.make_url("/").origin())

    async def login(self, role, **extra):
        response = await self.client.post(
            "/api/login",
            json={"client": role, "password": self.password, **extra},
            ssl=self.pin,
            headers={"Origin": self.origin},
        )
        self.assertEqual(response.status, 200)
        self.assertEqual(response.headers["Cache-Control"], "no-store")
        body = await response.json()
        if role != "web":
            self.assertFalse(response.cookies)
            self.assertEqual(set(body), {"token"})
            return body["token"]
        self.assertEqual(body, {"ok": True})
        cookie = response.cookies[access.COOKIE]
        self.assertTrue(cookie["secure"] and cookie["httponly"])
        self.assertEqual(cookie["samesite"], "Strict")
        self.assertEqual(cookie["path"], "/")
        self.assertFalse(cookie["domain"])
        return cookie.value

    async def post(self, token, endpoint="mode", body=None, **headers):
        return await self.client.post(
            f"/api/{endpoint}",
            ssl=self.pin,
            json=body or {},
            headers={"Authorization": f"Bearer {token}", **headers},
        )

    async def socket(self, token, *, accepted):
        async with self.client.ws_connect(
            "/ws", ssl=self.pin, origin=self.origin
        ) as ws:
            await ws.send_json({"token": token})
            if accepted:
                self.assertEqual((await ws.receive_json(timeout=3))["type"], "state")
            else:
                self.assertEqual(
                    (await ws.receive(timeout=3)).type, aiohttp.WSMsgType.CLOSE
                )
                self.assertEqual(ws.close_code, 4401)

    async def listen(self, token):
        ws = await self.client.ws_connect("/ws", ssl=self.pin, origin=self.origin)
        self.addAsyncCleanup(ws.close)
        await ws.send_json({"token": token})
        self.assertEqual((await ws.receive_json(timeout=3))["type"], "state")
        return ws

    async def test_logout_revokes_all_matching_subscriptions_before_next_event(self):
        await self.login("web")
        pc = await self.listen(await self.login("pc"))
        browser = await self.listen("@browser")
        other_tab = await self.listen("@browser")
        reply = await self.client.post("/api/logout", ssl=self.pin, json={})
        self.assertEqual(reply.status, 200)
        self.door.observe("gap")
        for ws in (browser, other_tab):
            self.assertEqual(
                (await ws.receive(timeout=3)).type, aiohttp.WSMsgType.CLOSE
            )
            self.assertEqual(ws.close_code, 4401)
        self.assertEqual((await pc.receive_json(timeout=3))["code"], "red")

    async def test_device_roles_legacy_compatibility_and_reload(self):
        pc = await self.login("pc")
        front = await self.login("front")
        self.assertNotEqual(pc, front)
        await self.socket(pc, accepted=True)
        await self.socket(front, accepted=False)
        self.assertEqual((await self.post(pc, "front", REPORT)).status, 401)
        for token in (front, self.pair.token):
            self.assertEqual((await self.post(token, "front", REPORT)).status, 200)
            reply = await self.post(token, body={"mode": "disarmed"})
            self.assertFalse((await reply.json())["armed"])
            reply = await self.post(pc, body={"mode": "armed"})
            self.assertTrue((await reply.json())["armed"])
        self.assertEqual(
            (await self.post(self.config.token, "front", REPORT)).status, 401
        )
        self.assertEqual(await self.login("front", session=front), front)
        self.assertNotEqual(await self.login("front", session=pc), pc)
        for filename in ("access.json", "sessions.json"):
            contents = json.dumps(
                json.loads((self.runtime / filename).read_bytes()), ensure_ascii=False
            )
            for secret in (
                self.password,
                pc,
                front,
                self.pair.token,
                self.config.token,
            ):
                self.assertNotIn(secret, contents)
        await self.client.close()
        await self.start()
        self.assertEqual((await self.post(pc)).status, 200)
        self.assertEqual((await self.post(front, "front", REPORT)).status, 200)

    async def test_browser_cookie_mode_subscription_and_logout(self):
        async def signed_in():
            reply = await self.client.get("/api/access", ssl=self.pin)
            return (await reply.json())["signed_in"]

        self.assertFalse(await signed_in())
        self.assertEqual((await self.post("@browser")).status, 401)
        token = await self.login("web")
        self.assertTrue(await signed_in())
        self.assertEqual((await self.post(token)).status, 401)
        self.assertEqual((await self.post("@browser", "front", REPORT)).status, 401)
        await self.socket("@browser", accepted=True)
        reply = await self.post("@browser", body={"mode": "disarmed"})
        self.assertFalse((await reply.json())["armed"])
        reply = await self.client.post("/api/logout", ssl=self.pin, json={})
        self.assertEqual(reply.status, 200)
        self.assertEqual(str(reply.cookies[access.COOKIE]["max-age"]), "0")
        self.assertFalse(await signed_in())
        self.assertFalse(access.Access(self.runtime).valid(token, "web"))
        self.assertEqual((await self.post("@browser")).status, 401)
        await self.socket("@browser", accepted=False)

    async def test_plain_http_and_cross_origin_rejected_before_login(self):
        body = {"client": "pc", "password": self.password}
        plain = await self.enterAsyncContext(
            TestClient(TestServer(front_app(self.door, self.pair.token)))
        )
        self.assertEqual((await plain.post("/api/login", json=body)).status, 403)
        token = await self.login("pc")
        response = await plain.post(
            "/api/mode", json={}, headers={"Authorization": f"Bearer {token}"}
        )
        self.assertEqual(response.status, 401)
        foreign = "https://other.invalid"
        for path in ("login", "mode", "logout"):
            reply = await self.post(token, path, body, Origin=foreign)
            self.assertEqual(reply.status, 403)
        with self.assertRaises(aiohttp.WSServerHandshakeError) as error:
            await self.client.ws_connect("/ws", ssl=self.pin, origin=foreign)
        self.assertEqual(error.exception.status, 403)

    async def test_validation_and_rate_limit_then_recovery(self):
        for body, expected in (
            ([], 400),
            ({"client": "invalid"}, 400),
            ({"client": "pc", "password": False}, 401),
            ({"client": "front", "password": "x" * 129}, 401),
            ({"client": "web", "password": "incorrect"}, 401),
        ):
            reply = await self.client.post("/api/login", ssl=self.pin, json=body)
            self.assertEqual(reply.status, expected)
            self.assertNotIn("incorrect", await reply.text())
        self.assertFalse(self.door.access.active)
        # Seed the failure window without spending time on nine more scrypt calls.
        now = time.monotonic()
        self.door.access.attempts.extend([now] * 9)
        reply = await self.client.post(
            "/api/login", ssl=self.pin, json={"client": "pc", "password": self.password}
        )
        self.assertEqual(reply.status, 429)
        self.assertGreater(int(reply.headers["Retry-After"]), 0)
        with patch.object(access, "time", wraps=time) as clock:
            clock.monotonic.return_value = now + 61
            self.assertTrue(await self.login("pc"))

    async def test_session_expiry(self):
        token = await self.login("pc")
        await self.login("web")
        browser = await self.listen("@browser")
        pc = await self.listen(token)
        legacy = await self.listen(self.config.token)
        with patch.object(access, "time", wraps=time) as clock:
            clock.time.return_value = time.time() + access.LIFETIME + 1
            # No detection. The periodic status check still enforces expiry.
            for ws in (browser, pc):
                self.assertEqual(
                    (await ws.receive(timeout=4)).type, aiohttp.WSMsgType.CLOSE
                )
                self.assertEqual(ws.close_code, 4401)
            self.assertEqual((await legacy.receive_json(timeout=3))["type"], "state")
            self.assertEqual((await self.post(token)).status, 401)
            await self.socket(token, accepted=False)
            self.assertFalse(access.Access(self.runtime).valid(token, "pc"))

    async def test_password_rotation_expires_sessions_but_keeps_front_certificate(self):
        old = await self.login("pc")
        original = Pairing.load(self.runtime).code()
        await self.client.close()
        new_password = secrets.token_urlsafe(20)

        def reset():
            output = io.StringIO()
            with (
                patch.object(access.getpass, "getpass", return_value=new_password),
                redirect_stdout(output),
            ):
                access.set_password(None, self.runtime)
            return output.getvalue()

        output = await asyncio.to_thread(reset)
        self.assertNotIn(new_password, output)
        self.assertNotIn(self.pair.token, output)
        self.assertEqual(Pairing.load(self.runtime).code(), original)
        await self.start()
        self.assertEqual((await self.post(old)).status, 401)
        rejected = await self.client.post(
            "/api/login", json={"client": "pc", "password": self.password}, ssl=self.pin
        )
        self.assertEqual(rejected.status, 401)
        self.password = new_password
        await self.socket(await self.login("pc"), accepted=True)

    def test_password_setup_rejects_invalid_inputs_without_overwriting_pair(self):
        record = (self.runtime / "access.json").read_bytes()
        for invalid in ("", " " * 12, "too short", "123456789012\n", "x" * 129):
            with self.assertRaises(ValueError):
                access.configure(self.runtime, invalid)
        with self.assertRaises(ValueError):
            access.set_password("192.168.0.16", self.runtime)
        with (
            patch.object(access.getpass, "getpass", side_effect=["first", "second"]),
            self.assertRaises(ValueError),
        ):
            access.set_password(None, self.runtime)
        self.assertEqual((self.runtime / "access.json").read_bytes(), record)
