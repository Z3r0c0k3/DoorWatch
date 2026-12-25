import asyncio
import unittest
from unittest.mock import call, patch

from aiohttp import web
from aiohttp.test_utils import TestServer

from doorwatch.agent import Receiver, request_mode, run_agent
from doorwatch.config import AgentConfig


def snapshot(event, armed=True, source="auto"):
    return {
        "type": "state",
        "demo": False,
        "status": "clear",
        "mode": "auto",
        "armed": armed,
        "mode_source": source,
        "mode_event_id": event,
        "owner_name": "테스트",
    }


class ReceiverTests(unittest.TestCase):
    def test_automatic_banner_only_once_after_connection_baseline(self):
        receiver = Receiver(False)
        self.assertIsNone(receiver.mode_update(snapshot("old")))
        self.assertIsNone(receiver.mode_update(snapshot("manual", source="manual")))
        self.assertEqual(receiver.mode_update(snapshot("next", False)), "disarmed")
        self.assertIsNone(receiver.mode_update(snapshot("next", False)))
        receiver.disconnected()
        self.assertIsNone(receiver.mode_update(snapshot("during-disconnect")))
        self.assertEqual(receiver.mode_update(snapshot("fresh", False)), "disarmed")
        self.assertIsNone(Receiver(True).mode_update(snapshot("demo")))

    def test_disarmed_snapshot_never_triggers_screen_switch(self):
        state = dict(snapshot("one", False), status="person", event_id="alert")
        self.assertIsNone(Receiver(False).update(state))


class AgentTests(unittest.IsolatedAsyncioTestCase):
    async def server(self, method, path, handler):
        app = web.Application()
        app.router.add_route(method, path, handler)
        server = await self.enterAsyncContext(TestServer(app))
        return AgentConfig(str(server.make_url("/ws").with_scheme("ws")), "test-code")

    async def test_status_and_mode_share_agent_credentials(self):
        received = []

        async def handle(request):
            received.append((request.headers["Authorization"], await request.json()))
            return web.json_response(dict(snapshot("event"), front_online=True))

        config = await self.server("POST", "/api/mode", handle)
        for mode in ("status", "auto"):
            status = await request_mode(config, mode)
            self.assertIn("자동 · 경계 활성화", status)
            self.assertIn("연결됨", status)
        self.assertEqual(
            received,
            [("Bearer test-code", {}), ("Bearer test-code", {"mode": "auto"})],
        )

    async def test_mode_rejects_redirect_without_following(self):
        async def handle(request):
            raise web.HTTPTemporaryRedirect(location="/other")

        config = await self.server("POST", "/api/mode", handle)
        with self.assertRaisesRegex(ValueError, "307"):
            await request_mode(config, "armed")

    async def test_mode_auth_error_never_prints_response_or_token(self):
        async def handle(request):
            raise web.HTTPUnauthorized(text="test-code")

        config = await self.server("POST", "/api/mode", handle)
        with self.assertRaises(ValueError) as exc:
            await request_mode(config, "disarmed")
        self.assertNotIn(config.token, str(exc.exception))

    async def test_only_apply_subscriber_receives_mode_banners(self):
        async def stream(request):
            socket = web.WebSocketResponse()
            await socket.prepare(request)
            await socket.receive_json()
            for state in (
                snapshot(None),
                snapshot("one"),
                snapshot("one"),
                snapshot("two", False),
                snapshot("three", source="manual"),
            ):
                await socket.send_json(state)
            await socket.receive()
            return socket

        config = await self.server("GET", "/ws", stream)
        with patch("doorwatch.agent.desktop.react") as react:
            async with asyncio.TaskGroup() as group:
                agents = [
                    group.create_task(run_agent(config, apply=enabled))
                    for enabled in (False, True)
                ]
                async with asyncio.timeout(3):
                    while react.call_count < 2:
                        await asyncio.sleep(0.01)
                for agent in agents:
                    agent.cancel()
            self.assertEqual(
                react.call_args_list,
                [
                    call("armed", owner_name="테스트"),
                    call("disarmed", owner_name="테스트"),
                ],
            )
