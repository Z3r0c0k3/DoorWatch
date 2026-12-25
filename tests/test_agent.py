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
    def test_only_red_runs_protocol_even_on_legacy_server(self):
        receiver = Receiver(False)
        event = dict(snapshot(None), status="person", event_id="one", reason="door")
        self.assertIsNone(receiver.update(event))
        self.assertIsNone(receiver.update(dict(event, reason="gap", code="yellow")))
        self.assertEqual(receiver.update(dict(event, reason="gap", code="red")), "gap")
        self.assertIsNone(receiver.update(dict(event, reason="person", code="red")))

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

    async def test_live_actions_keep_connection_and_visit_history(self):
        connected = 0
        observed = []
        enabled = False
        done = asyncio.Event()

        async def stream(request):
            nonlocal connected
            connected += 1
            ws = web.WebSocketResponse()
            await ws.prepare(request)
            await ws.receive_json()
            door = dict(snapshot("old"), status="person", event_id="1", reason="person")
            away = dict(door, mode_event_id="away", armed=False, event_id="2")
            for state in (
                door,
                door,
                dict(door, event_id="3", reason="gap"),
                away,
                away,
                snapshot("back"),
                dict(snapshot("back"), status="person", event_id="4"),
            ):
                await ws.send_json(state)
            await ws.close()
            return ws

        async def action(event, name):
            nonlocal enabled
            observed.append((event, name, enabled))
            if event == "person":
                enabled = True  # Changing the policy must not replay this visit.
            if event == "offline":
                done.set()

        config = await self.server("GET", "/ws", stream)
        with patch("doorwatch.agent.desktop.react") as react:
            async with asyncio.TaskGroup() as group:
                agent = group.create_task(
                    run_agent(config, apply=True, on_action=action)
                )
                await asyncio.wait_for(done.wait(), 3)
                agent.cancel()
            react.assert_not_called()
        self.assertEqual(connected, 1)
        self.assertEqual(
            observed,
            [
                ("person", None, False),
                ("gap", None, True),
                ("disarmed", "테스트", True),
                ("armed", "테스트", True),
                ("person", None, True),
                ("offline", None, True),
            ],
        )

    async def test_local_action_error_does_not_disconnect_or_repeat_offline(self):
        events = []
        closed = asyncio.Event()

        async def stream(request):
            ws = web.WebSocketResponse()
            await ws.prepare(request)
            await ws.receive_json()
            await ws.send_json(dict(snapshot(None), status="person", event_id="1"))
            await ws.send_json(snapshot("one"))
            for _ in range(2):
                await ws.send_json(dict(snapshot("one"), status="offline"))
            await ws.close()
            return ws

        async def action(event, name):
            events.append(event)
            if event == "person":
                raise OSError("private details")

        def state(data):
            if data is None:
                closed.set()

        config = await self.server("GET", "/ws", stream)
        with self.assertLogs("doorwatch.agent", "ERROR") as logs:
            async with asyncio.TaskGroup() as group:
                agent = group.create_task(
                    run_agent(config, on_state=state, on_action=action)
                )
                await asyncio.wait_for(closed.wait(), 3)
                agent.cancel()
        self.assertEqual(events, ["person", "armed", "offline"])
        self.assertNotIn("private details", str(logs.output))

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
