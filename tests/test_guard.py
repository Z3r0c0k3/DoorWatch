import asyncio
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import aiohttp
from aiohttp.test_utils import TestClient, TestServer

from doorwatch.config import ServerConfig
from doorwatch.guard import Guard
from doorwatch.pairing import Pairing, prepare_pairing
from doorwatch.server import Door, create_app, front_app


class GuardTests(unittest.TestCase):
    def test_confirmation_grace_errors_and_reconnect(self):
        guard = Guard()
        guard.select("disarmed")
        guard.select("auto")
        with patch("doorwatch.guard.time.monotonic") as clock:

            def report(t, result, expected):
                clock.return_value = t
                guard.report(True, result)
                self.assertIs(guard.armed, expected)

            report(1, True, False)
            report(1.1, True, False)
            report(2, True, True)
            event = guard.event_id
            report(3, False, True)
            report(6, False, True)
            report(7, None, True)
            report(8, False, True)
            clock.return_value = 14
            self.assertFalse(guard.snapshot()["front_online"])
            self.assertIsNone(guard.snapshot()["presence"])
            report(15, False, True)
            report(18, False, True)
            self.assertEqual(event, guard.event_id)
            report(20, False, False)
            self.assertNotEqual(event, guard.event_id)
            self.assertEqual(guard.source, "auto")
            report(21, True, False)
            report(22, True, True)
            report(23, False, True)
            report(24, True, True)
            guard.report(False, False)
            self.assertIsNone(guard.snapshot()["presence"])
            self.assertTrue(guard.armed)

    def test_manual_control_wins_and_only_choice_persists(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        guard = Guard(root)
        guard.select("disarmed")
        with patch("doorwatch.guard.time.monotonic", side_effect=[1, 2, 3]):
            for _ in range(3):
                guard.report(True, True)
        self.assertFalse(guard.armed)
        self.assertFalse(Guard(root).armed)
        guard.select("auto")
        self.assertFalse(guard.armed)
        self.assertTrue(Guard(root).armed)
        self.assertEqual(Guard(root).mode, "auto")
        self.assertEqual((root / "mode").read_text(), "auto")
        self.assertIsNone(Guard(root).snapshot()["presence"])

    def test_active_visit_cleared_and_partial_hits_not_replayed(self):
        door = Door(ServerConfig("", "", hits=2))
        door.observe("gap")
        first = door.event_id
        self.assertIsNotNone(first)
        before = door.guard.snapshot()
        door.guard.select("disarmed")
        door.guard_changed(before)
        self.assertEqual(door.status, "clear")
        self.assertEqual(door.code, "idle")
        for value in ("door", "gap", True, True, True):
            door.observe(value)
            self.assertEqual(door.status, "clear")
            self.assertIsNone(door.event_id)
        door.observe(None)
        self.assertEqual(door.status, "offline")
        self.assertEqual(door.code, "black")
        door.guard.select("armed")
        door.observe(True)
        self.assertIsNone(door.event_id)
        door.observe("gap")
        self.assertIsNotNone(door.event_id)
        self.assertNotEqual(first, door.event_id)

    def test_disarm_clears_warning_and_rearm_has_no_lingering_motion(self):
        door = Door(ServerConfig("", ""))
        door.observe("door")
        self.assertEqual(door.code, "yellow")
        for mode, expected in (("disarmed", "idle"), ("armed", "green")):
            before = door.guard.snapshot()
            door.guard.select(mode)
            door.guard_changed(before)
            door.observe(False)
            self.assertIsNone(door.reason)
            self.assertEqual(door.code, expected)


class ControlTests(unittest.IsolatedAsyncioTestCase):
    async def client(self, app, **options):
        client = TestClient(TestServer(app, **options))
        self.addAsyncCleanup(client.close)
        await client.start_server()
        return client

    async def test_manual_api_and_broadcast(self):
        config = ServerConfig("", "pc-code")
        client = await self.client(
            create_app(config, monitor=lambda *args, **kwargs: None)
        )
        self.assertEqual((await client.post("/api/mode", json={})).status, 401)
        headers = {"Authorization": "Bearer pc-code"}
        ws = await client.ws_connect("/ws")
        await ws.send_json({"token": "pc-code"})
        self.assertTrue((await ws.receive_json())["armed"])
        for invalid in ([], {"mode": "clear"}, {"armed": False}, {"mode": True}):
            response = await client.post("/api/mode", json=invalid, headers=headers)
            self.assertEqual(response.status, 400)
        cross = dict(headers, Origin="https://other.invalid")
        self.assertEqual(
            (await client.post("/api/mode", json={}, headers=cross)).status, 403
        )
        response = await client.post(
            "/api/mode", json={"mode": "disarmed"}, headers=headers
        )
        expected = await response.json()
        self.assertFalse(expected["armed"])
        self.assertEqual(expected["mode_source"], "manual")
        async with asyncio.timeout(2):
            while (await ws.receive_json())["armed"]:
                pass
        self.assertEqual(
            (await client.post("/api/front", json={}, headers=headers)).status, 404
        )
        demo = await self.client(create_app(config, demo=True))
        self.assertEqual(
            (await demo.post("/api/mode", json={}, headers=headers)).status, 404
        )

    async def test_private_endpoint_tls_auth_and_automatic_transition(self):
        runtime = Path(self.enterContext(tempfile.TemporaryDirectory()))
        with self.assertRaises(ValueError):
            prepare_pairing("0.0.0.0", runtime)
        pairing = prepare_pairing("192.168.1.12", runtime)
        self.assertEqual(Pairing.load(runtime).code(), pairing.code())
        self.assertEqual(prepare_pairing(pairing.host, runtime).code(), pairing.code())
        digest, token = pairing.code().split("#")[1].split(".")
        door = Door(ServerConfig("", "pc-code"))
        door.guard.select("disarmed")
        door.guard.select("auto")
        server = TestServer(front_app(door, token))
        client = TestClient(server)
        self.addAsyncCleanup(client.close)
        await server.start_server(ssl=pairing.tls())
        pin = aiohttp.Fingerprint(bytes.fromhex(digest))
        endpoint = "/api/front"
        headers = {"Authorization": "Bearer " + token}
        wrong = {"Authorization": "Bearer pc-code"}
        self.assertEqual(
            (await client.post(endpoint, json={}, ssl=pin, headers=wrong)).status, 401
        )
        self.assertEqual(
            (await client.get("/ws", ssl=pin, headers=headers)).status, 404
        )
        for choice in ("armed", "disarmed", "auto"):
            response = await client.post(
                "/api/mode", ssl=pin, headers=headers, json={"mode": choice}
            )
            self.assertEqual(response.status, 200)
            self.assertEqual((await response.json())["mode"], choice)
        for invalid in (
            {"mode": "armed"},
            {"present": False, "registered": False},
            {"present": 1, "registered": True},
            {"registered": True, "present": None, "face": "data"},
        ):
            self.assertEqual(
                (
                    await client.post(endpoint, json=invalid, headers=headers, ssl=pin)
                ).status,
                400,
            )

        async def report():
            reply = await client.post(
                endpoint,
                json={"present": True, "registered": True},
                headers=headers,
                ssl=pin,
            )
            self.assertEqual(reply.status, 200)
            self.assertNotIn(token, await reply.text())
            return await reply.json()

        self.assertFalse((await report())["armed"])
        door.guard.since -= 1
        result = await report()
        self.assertTrue(result["armed"])
        self.assertEqual(result["mode_source"], "auto")
        self.assertTrue(result["front_online"])
        self.assertIsNotNone(result["mode_event_id"])
