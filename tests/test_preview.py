import asyncio
import threading
import unittest
from unittest.mock import patch

from aiohttp import WSMsgType, WSServerHandshakeError
from aiohttp.test_utils import TestClient, TestServer

from doorwatch.config import ServerConfig
from doorwatch.server import create_app


class PreviewTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.stopped = threading.Event()
        self.inputs = []
        self.config = ServerConfig(
            "rtsp://user:private@camera.test/stream",
            "private-code",
            layout="door_gap",
            motion_pixels=3,
            gap_area=60,
            hits=2,
        )
        self.load = self.enterContext(
            patch.object(ServerConfig, "load", return_value=self.config)
        )

        def camera(source, model, roi, threshold, fps, emit, stop, **options):
            self.inputs.append((source, options))
            options["gap_info"](86)
            emit("gap")
            options["preview"](b"test-image")
            stop.wait(5)
            self.stopped.set()

        demo = create_app(ServerConfig("", ""), demo=True, monitor=camera)
        self.client = await self.enterAsyncContext(TestClient(TestServer(demo)))
        self.origin = str(self.client.make_url("/")).rstrip("/")

    async def start(self, **params):
        ws = await self.client.ws_connect("/camera", origin=self.origin)
        await ws.send_json({"type": "start", **params})
        return ws

    async def test_preview_needs_same_origin_and_exact_start_command(self):
        for origin in (None, "https://unrelated.test"):
            with self.assertRaises(WSServerHandshakeError) as err:
                await self.client.ws_connect("/camera", origin=origin)
            self.assertEqual(err.exception.status, 403)
        ws = await self.start(source="rtsp://override.test/")
        self.assertEqual((await ws.receive(timeout=2)).type, WSMsgType.CLOSE)
        self.load.assert_not_called()
        self.assertEqual(self.inputs, [])

    async def test_production_has_no_camera_route(self):
        app = create_app(self.config, monitor=lambda *a, **kw: None)
        async with TestClient(TestServer(app)) as client:
            self.assertEqual((await client.get("/camera")).status, 404)

    async def test_preview_isolated_from_demo_and_stops_on_close(self):
        subscriber = await self.client.ws_connect("/ws")
        await subscriber.send_json({"token": ""})
        self.assertEqual((await subscriber.receive_json(timeout=2))["status"], "clear")
        ws = await self.start()
        messages = [await ws.receive(timeout=2) for _ in range(3)]
        states = [msg.json() for msg in messages if msg.type == WSMsgType.TEXT]
        self.assertEqual([m["status"] for m in states], ["starting", "person"])
        self.assertEqual([m["code"] for m in states], ["black", "red"])
        self.assertEqual([m["layout"] for m in states], ["door_gap", "door_gap"])
        self.assertEqual(states[1]["reason"], "gap")
        self.assertEqual(states[1]["gap_px"], 86)
        self.assertNotIn("owner_name", states[1])
        self.assertNotIn("mode", states[1])
        self.assertNotIn("private", str(states))
        self.assertIn(b"test-image", [msg.data for msg in messages])
        [(source, options)] = self.inputs
        self.assertEqual(source, self.config.source)
        self.assertEqual(options["motion_pixels"], 3)
        self.assertEqual(options["gap_area"], 60)
        await subscriber.send_json({"type": "simulate", "reason": "door"})
        simulated = await subscriber.receive_json(timeout=2)
        self.assertEqual(simulated["reason"], "door")
        self.assertEqual(simulated["code"], "yellow")
        self.assertNotIn("gap_px", simulated)
        other = await self.start()
        self.assertEqual((await other.receive_json(timeout=2))["type"], "error")
        self.load.assert_called_once()
        await ws.close()
        self.assertTrue(await asyncio.to_thread(self.stopped.wait, 2))

    async def test_preview_heartbeat_reports_lost_edges(self):
        ws = await self.start()
        for _ in range(3):
            await ws.receive(timeout=2)
        self.inputs[0][1]["gap_info"](None)
        heartbeat = await ws.receive_json(timeout=4)
        self.assertIsNone(heartbeat["gap_px"])
        self.assertEqual(heartbeat["status"], "person")
        await ws.close()

    async def test_missing_setting_and_file_source_are_rejected_then_reloaded(self):
        self.load.side_effect = [
            ValueError("server.toml source"),
            ServerConfig("private.avi", ""),
            self.config,
        ]
        for _ in range(2):
            ws = await self.start()
            error = await ws.receive_json(timeout=2)
            self.assertEqual(error["type"], "error")
            self.assertNotIn("private", str(error))
            self.assertEqual(self.inputs, [])
            await ws.close()
        ws = await self.start()
        self.assertEqual((await ws.receive_json(timeout=2))["status"], "starting")
        await ws.close()
        self.assertEqual(self.load.call_count, 3)
