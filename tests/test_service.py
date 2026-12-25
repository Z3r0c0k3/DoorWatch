import asyncio
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from aiohttp import WSMsgType, WSServerHandshakeError
from aiohttp.test_utils import TestClient, TestServer

from doorwatch.agent import Receiver, run_agent
from doorwatch.config import AgentConfig, ServerConfig, initialize
from doorwatch.server import Door, create_app


class ConfigurationTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        initialize(self.root)
        self.server = self.root / "server.toml"
        self.agent = self.root / "agent.toml"

    def test_codes_match_and_second_init_does_not_replace_files(self):
        before = self.server.read_bytes()
        with self.assertRaises(ValueError):
            initialize(self.root)
        self.assertEqual(self.server.read_bytes(), before)
        with self.assertRaises(ValueError):
            ServerConfig.load(self.server)
        self.server.write_bytes(
            before.replace(b"source = ''", b"source = 'rtsp://example.test/feed'")
        )
        settings = ServerConfig.load(self.server)
        self.assertEqual(settings.layout, "door_gap")
        self.assertEqual(settings.hits, 2)
        self.assertEqual(settings.motion_pixels, 2.0)
        self.assertEqual(settings.gap_area, 50)
        self.assertNotIn(b"foot_threshold", before)
        self.assertEqual(settings.token, AgentConfig.load(self.agent).token)
        self.assertNotIn(settings.token, repr(settings))
        self.assertNotIn(settings.source, self.agent.read_text(encoding="utf8"))

    def test_invalid_region_cannot_start(self):
        original = self.server.read_text(encoding="utf8").replace(
            "source = ''", "source = 'rtsp://example.test/a'"
        )
        self.server.write_text(
            original.replace("[0.05, 0.075, 1.0, 1.0]", "[0.8, 0.1, 0.4, 1]"),
            encoding="utf8",
        )
        with self.assertRaisesRegex(ValueError, "roi"):
            ServerConfig.load(self.server)

    def test_rtsp_credentials_are_encoded_only_in_memory(self):
        original = self.server.read_text(encoding="utf8")
        updated = (
            original.replace(
                "source = ''", "source = 'rtsp://camera.test:8554/a%20b?x=1&y=2'"
            )
            .replace("rtsp_username = ''", "rtsp_username = 'user@home'")
            .replace("rtsp_password = ''", "rtsp_password = 'pass:#/% 42'")
        )
        self.server.write_text(updated, encoding="utf8")
        config = ServerConfig.load(self.server)
        self.assertEqual(
            config.source,
            "rtsp://user%40home:pass%3A%23%2F%25%2042@camera.test:8554/a%20b?x=1&y=2",
        )
        self.assertEqual(self.server.read_text(encoding="utf8"), updated)
        self.assertNotIn("user%40home", repr(config))
        self.assertNotIn("rtsp_password", self.agent.read_text(encoding="utf8"))

    def test_legacy_rtsp_address_without_new_settings_still_works(self):
        url = "rtsps://camera:p%40ss@camera.test/path"
        self.server.write_text(
            f"source = '{url}'\ntoken = 'test-server-token-0001'", encoding="utf8"
        )
        self.assertEqual(ServerConfig.load(self.server).source, url)

    def test_incomplete_duplicate_or_non_string_auth_errors_are_private(self):
        for host, username, password in [
            ("camera.test", "'private'", "''"),
            ("camera.test", "''", "'private'"),
            ("camera.test", "'private'", "12345"),
            ("secret:private@camera.test", "'new'", "'newpass'"),
        ]:
            with self.subTest(host=host):
                self.server.write_text(
                    f"source = 'rtsp://{host}/path'\ntoken = 'test-server-token-0001'\n"
                    f"rtsp_username = {username}\nrtsp_password = {password}\n",
                    encoding="utf8",
                )
                with self.assertRaisesRegex(ValueError, "rtsp_password") as caught:
                    ServerConfig.load(self.server)
                self.assertNotIn("private", str(caught.exception))

    def test_motion_limits_reject_zero_and_negative_values(self):
        original = self.server.read_text(encoding="utf8")
        for key, value in (("motion_pixels", "0"), ("gap_area", "-1")):
            with self.subTest(key=key):
                lines = [
                    f"{key} = {value}" if line.startswith(key + " =") else line
                    for line in original.splitlines()
                ]
                self.server.write_text("\n".join(lines), encoding="utf8")
                with self.assertRaises(ValueError):
                    ServerConfig.settings(self.server)


class StatusTests(unittest.TestCase):
    def test_motion_warns_then_gap_escalates_and_triggers_only_once(self):
        with patch("doorwatch.server.time.monotonic", return_value=0) as clock:
            door = Door(ServerConfig("", "", hits=2, clear_seconds=4))
            receiver = Receiver(False)
            self.assertEqual(door.code, "black")
            door.observe(False)
            self.assertEqual(door.code, "green")
            door.observe("door")
            warning = door.snapshot()
            self.assertEqual(warning["code"], "yellow")
            self.assertEqual(warning["status"], "clear")
            self.assertEqual(warning["reason"], "door")
            self.assertIsNone(warning["event_id"])
            self.assertIsNone(warning["last_person_at"])
            self.assertIsNone(receiver.update(warning))
            door.observe("gap")
            first = door.snapshot()
            self.assertEqual(first["code"], "red")
            self.assertEqual(first["status"], "person")
            self.assertIsNotNone(first["event_id"])
            self.assertIsNotNone(first["last_person_at"])
            self.assertEqual(receiver.update(first), "gap")
            clock.return_value = 1
            for signal in ("door", "gap", True, True):
                door.observe(signal)
                self.assertEqual(door.snapshot(), first)
                self.assertIsNone(receiver.update(door.snapshot()))
            clock.return_value = 4
            door.observe(False)
            self.assertEqual(door.status, "person")
            clock.return_value = 5
            door.observe(False)
            self.assertEqual(door.status, "clear")
            self.assertIsNone(door.reason)
            door.observe("gap")
            self.assertNotEqual(door.event_id, first["event_id"])
            self.assertEqual(receiver.update(door.snapshot()), "gap")
            door.observe(None)
            self.assertIsNone(door.reason)
            self.assertEqual(door.code, "black")

    def test_motion_cannot_mask_person_confirmation_or_extend_red(self):
        with patch("doorwatch.server.time.monotonic", return_value=0) as clock:
            door = Door(ServerConfig("", "", hits=2, clear_seconds=4))
            for signal in ("door", True, "door"):
                door.observe(signal)
                self.assertEqual(door.code, "yellow")
            door.observe(True)
            self.assertEqual(door.code, "red")
            self.assertEqual(door.reason, "person")
            clock.return_value = 3
            door.observe("door")
            self.assertEqual(door.code, "red")
            clock.return_value = 4
            door.observe(False)
            self.assertEqual(door.code, "yellow")
            self.assertIsNone(door.event_id)
            clock.return_value = 7
            door.observe(False)
            self.assertEqual(door.code, "green")
            self.assertIsNone(door.reason)

    def test_repeated_wind_only_warns_until_the_door_settles(self):
        with patch("doorwatch.server.time.monotonic") as clock:
            clock.return_value = 0
            door = Door(ServerConfig("", "", clear_seconds=4))
            for t in range(10):
                clock.return_value = t
                door.observe("door")
                door.observe(False)
                self.assertEqual(door.code, "yellow")
                self.assertIsNone(door.last_person_at)
                self.assertIsNone(door.event_id)
            clock.return_value = 13
            door.observe(False)
            self.assertEqual(door.code, "green")
            door.observe("door")
            door.observe(None)
            self.assertEqual(door.code, "black")
            door.observe(False)
            self.assertEqual(door.code, "green")

    def test_debounce_and_rearm(self):
        with patch("doorwatch.server.time.monotonic", return_value=0) as clock:
            door = Door(ServerConfig("", "", hits=2, clear_seconds=4))
            door.observe(False)
            door.observe(True)
            door.observe(False)
            door.observe(True)
            self.assertEqual(door.status, "clear")
            door.observe(True)
            self.assertEqual(door.status, "person")
            first = door.event_id
            clock.return_value = 3
            door.observe(False)
            self.assertEqual(door.event_id, first)
            door.observe(True)
            clock.return_value = 6
            door.observe(False)
            self.assertEqual(door.status, "person")
            clock.return_value = 7
            door.observe(False)
            self.assertEqual(door.status, "clear")
            door.observe(True)
            door.observe(True)
            self.assertNotEqual(door.event_id, first)
            door.observe(None)
            self.assertEqual(door.status, "offline")

    def test_duplicate_event_on_reconnect_has_no_side_effect(self):
        receiver = Receiver(False)
        event = {"type": "state", "status": "person", "event_id": "one", "demo": False}
        self.assertEqual(receiver.update(event), "person")
        self.assertIsNone(receiver.update(event))
        self.assertEqual(receiver.disconnected(), "offline")
        self.assertIsNone(receiver.disconnected())
        self.assertIsNone(receiver.update(event))
        self.assertEqual(receiver.update(dict(event, event_id="two")), "person")
        for bad in [
            None,
            {},
            dict(event, demo=True),
            dict(event, event_id=None),
            dict(event, status="restore"),
            dict(event, reason="restore"),
        ]:
            with self.assertRaises(ValueError):
                receiver.update(bad)


class ServiceTests(unittest.IsolatedAsyncioTestCase):
    async def start(self, demo=False, layout="standard"):
        def fake_camera(source, model, roi, threshold, fps, emit, stop, **options):
            self.emit = emit
            self.options = options
            emit(False)
            stop.wait()

        config = ServerConfig(
            "rtsp://private.test", "" if demo else "secret", hits=2, layout=layout
        )
        app = create_app(config, demo=demo, monitor=fake_camera)
        self.client = await self.enterAsyncContext(TestClient(TestServer(app)))
        self.ws_url = str(self.client.make_url("/ws")).replace("http://", "ws://")

    async def socket(self, token):
        ws = await self.client.ws_connect("/ws")
        await ws.send_json({"token": token})
        return ws

    async def test_demo_fanout(self):
        await self.start(demo=True)
        first, second = await self.socket(""), await self.socket("")
        for ws in (first, second):
            self.assertEqual((await ws.receive_json(timeout=2))["status"], "clear")
        await first.send_json({"type": "simulate"})
        event = await first.receive_json(timeout=2)
        self.assertEqual(event["status"], "person")
        self.assertEqual(event["reason"], "person")
        self.assertEqual(await second.receive_json(timeout=2), event)
        later = await self.socket("")
        self.assertEqual(await later.receive_json(timeout=2), event)

    async def test_demo_allows_named_motion(self):
        await self.start(demo=True)
        ws = await self.socket("")
        self.assertEqual((await ws.receive_json(timeout=2))["code"], "green")
        await ws.send_json({"type": "simulate", "reason": "door"})
        warning = await ws.receive_json(timeout=2)
        self.assertEqual(warning["code"], "yellow")
        self.assertIsNone(warning["event_id"])
        await ws.send_json({"type": "simulate", "reason": "gap"})
        event = await ws.receive_json(timeout=2)
        self.assertEqual(event["code"], "red")
        self.assertEqual(event["reason"], "gap")
        self.assertEqual(Receiver(True).update(event), "gap")

    async def test_no_state_before_auth_or_cross_origin(self):
        await self.start()
        self.assertEqual(await (await self.client.get("/info")).json(), {"demo": False})
        with self.assertRaises(WSServerHandshakeError):
            await self.client.ws_connect("/ws", origin="https://example.test")
        ws = await self.socket("wrong")
        self.assertEqual((await ws.receive(timeout=2)).type, WSMsgType.CLOSE)
        self.assertEqual(ws.close_code, 4401)
        with self.assertRaises(ValueError):
            await asyncio.wait_for(run_agent(AgentConfig(self.ws_url, "wrong")), 3)

    async def test_live_rejects_simulation_and_sends_only_status(self):
        await self.start()
        ws = await self.socket("secret")
        data = await ws.receive_json(timeout=2)
        self.assertEqual(
            set(data),
            {
                "type",
                "status",
                "code",
                "reason",
                "demo",
                "event_id",
                "last_person_at",
                "mode",
                "armed",
                "mode_event_id",
                "mode_source",
                "front_online",
                "registered",
                "presence",
                "owner_name",
            },
        )
        self.assertIsNone(data["reason"])
        self.assertIsNone(self.options["motion_pixels"])
        await ws.send_json({"type": "simulate"})
        self.assertEqual((await ws.receive(timeout=2)).type, WSMsgType.CLOSE)

    async def test_last_frame_person_before_disconnect_is_not_lost(self):
        await self.start()
        ws = await self.socket("secret")
        async with asyncio.timeout(3):
            while (await ws.receive_json())["status"] != "clear":
                pass
            self.emit(True)
            self.emit(True)
            self.emit(None)
            self.assertEqual((await ws.receive_json())["code"], "red")
            self.assertEqual((await ws.receive_json())["code"], "black")

    async def test_stale_camera_triggers_black_and_recovers(self):
        await self.start()
        ws = await self.socket("secret")
        async with asyncio.timeout(3):
            while (await ws.receive_json())["code"] != "green":
                pass
            with patch("doorwatch.server.STALE_SECONDS", 0):
                stale = await ws.receive_json()
                self.assertEqual(stale["code"], "black")
                self.assertEqual(stale["status"], "offline")
            self.emit(False)
            self.assertEqual((await ws.receive_json())["code"], "green")

    async def test_agent_stays_dry_unless_enabled(self):
        await self.start(layout="door_gap")
        with patch("doorwatch.agent.desktop.react") as react:

            async def expect(status):
                async with asyncio.timeout(3):
                    while status not in [call.args[0] for call in react.call_args_list]:
                        await asyncio.sleep(0.01)

            async with asyncio.TaskGroup() as group:
                agents = [
                    group.create_task(
                        run_agent(
                            AgentConfig(self.ws_url, "secret", number),
                            apply=number == 2,
                        )
                    )
                    for number in (1, 2)
                ]
                ws = await self.socket("secret")
                async with asyncio.timeout(3):
                    while (await ws.receive_json())["code"] != "green":
                        pass
                self.assertEqual(self.options, {"motion_pixels": 2.0, "gap_area": 50})
                self.emit("door")
                self.assertEqual((await ws.receive_json(timeout=2))["code"], "yellow")
                self.emit("gap")
                await expect("gap")
                self.emit(True)
                self.emit(True)
                self.emit(None)
                await expect("offline")
                for agent in agents:
                    agent.cancel()
            self.assertEqual(
                [c.args for c in react.call_args_list], [("gap", 2), ("offline", 2)]
            )
