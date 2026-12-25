import asyncio
import json
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

from aiohttp import web
from aiohttp.test_utils import TestServer

from doorwatch import app
from doorwatch.config import AgentConfig


class DesktopSettingsTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.path = self.root / "agent.toml"

    def test_import_resolves_relative_ca_and_roundtrips(self):
        ca = self.root / "집.crt"
        ca.touch()
        self.path.write_text(
            'url = "wss://example.org:8765/ws"\ntoken = "example-test-code-0003"\n'
            'space = 7\nca_file = "집.crt"\n',
            encoding="utf-8",
        )
        fields = app.agent_settings(self.path)
        self.assertEqual(fields["ca_file"], str(ca.resolve()))
        fields["token"] += '"'
        app.save_agent(self.path, fields)
        self.assertEqual(app.agent_settings(self.path), fields)

    def test_invalid_change_does_not_overwrite_old_credentials(self):
        fields = {
            "url": "ws://127.0.0.1:8765/ws",
            "token": "unit-test-token-00000",
            "space": "2",
            "ca_file": "",
        }
        app.save_agent(self.path, fields)
        before = self.path.read_bytes()
        for key, value in (
            ("url", "ftp://bad"),
            ("space", "0"),
            ("token", ""),
            ("ca_file", str(self.root / "missing.crt")),
        ):
            with self.assertRaises(ValueError):
                app.save_agent(self.path, dict(fields, **{key: value}))
            self.assertEqual(self.path.read_bytes(), before)
            self.assertEqual(list(self.root.iterdir()), [self.path])

    def test_settings_never_enable_a_feature_from_corrupt_or_truthy_non_boolean_data(
        self,
    ):
        pref = self.root / "desktop.json"
        for value in (None, "[", "[]", '{"auto_update":1,"apply":"yes"}'):
            if value is not None:
                pref.write_text(value)
            self.assertEqual(app.preferences(pref), (app.Actions(), False))
        app.write_private(pref, json.dumps({"auto_update": True}))
        self.assertEqual(app.preferences(pref), (app.Actions(), True))

    def test_agent_only_settings_ignore_legacy_preferences(self):
        pref = self.root / "desktop.json"
        pref.write_text('{"start_server": true, "apply": true, "auto_update": false}')
        self.assertEqual(app.preferences(pref), (app.Actions(enabled=True), False))

    def test_older_profiles_never_opt_in_to_lock(self):
        pref = self.root / "desktop.json"
        previous = app.Actions().as_dict()
        del previous["lock_if_blocked"]
        pref.write_text(json.dumps({"apply": True, "actions": previous}))
        self.assertEqual(app.preferences(pref), (app.Actions(enabled=True), False))

    def test_actions_roundtrip_and_auto_update_keeps_the_saved_plan(self):
        gui = app.App.__new__(app.App)
        gui.pref_path = self.root / "desktop.json"
        update = Mock()
        update.get.return_value = True
        gui.prefs = {"auto_update": update}
        gui.actions = app.Actions(
            enabled=True,
            screen="windows",
            space=6,
            targets=(("display1", "editor-window", True),),
            fallback=False,
            notify=False,
            lock_if_blocked=True,
        )
        gui.connect = Mock()
        gui.persist(gui.actions)
        self.assertEqual(app.preferences(gui.pref_path), (gui.actions, True))
        update.get.return_value = False
        gui.save_pref("auto_update")
        self.assertEqual(app.preferences(gui.pref_path), (gui.actions, False))
        gui.connect.assert_not_called()

    def test_bad_settings_do_not_enable_a_screen_action(self):
        pref = self.root / "desktop.json"
        for invalid in (
            [],
            {},
            None,
            {"notify": []},
            "bad",
            *(
                dict(app.Actions().as_dict(), **change)
                for change in [
                    {"screen": "windows"},
                    {"screen": "unknown"},
                    {"targets": [["screen", "id", 1]]},
                    {"notify": "gap"},
                    {"notify": ["unknown"]},
                    {"fallback": "yes"},
                    {"lock_if_blocked": 1},
                    {"lock_if_blocked": "false"},
                    {"space": True},
                    {"space": 0},
                    {"enabled": True},
                ]
            ),
        ):
            with self.subTest(invalid=invalid):
                pref.write_text(
                    json.dumps({"apply": True, "actions": invalid, "auto_update": True})
                )
                self.assertEqual(app.preferences(pref), (app.Actions(), True))

    def test_failed_write_leaves_live_actions_alone(self):
        gui = app.App.__new__(app.App)
        gui.actions = app.Actions()
        gui.draft = Mock(return_value=app.Actions(enabled=True))
        gui.persist = Mock(side_effect=OSError())
        gui.action_note = Mock()
        gui.save_actions()
        self.assertFalse(gui.actions.enabled)
        self.assertEqual(gui.action_note.config.call_args.kwargs["fg"], app.ALERT)

    def test_closing_for_update_leaves_only_the_agent_config(self):
        gui = app.App.__new__(app.App)
        gui.jobs = Mock()
        gui.root = Mock()
        gui.receiver = Mock()
        gui.closing = False
        gui.installing = True
        gui.close(updated=True)
        gui.receiver.cancel.assert_called_once_with()
        gui.jobs.close.assert_called_once_with()
        gui.root.destroy.assert_called_once_with()
        self.assertTrue(gui.destroyed)

    def test_status_distinguishes_alarm_from_camera_failure_and_disarmed(self):
        state = {"status": "person", "reason": "gap", "armed": True}
        self.assertIn("문틈", app.describe(state)[0])
        self.assertIn("해제", app.describe(dict(state, armed=False))[0])
        self.assertIn("끊김", app.describe(dict(state, status="offline"))[2])
        self.assertIn("연결 대기", app.describe(None)[0])
        self.assertIn(
            "본인 확인",
            app.describe(
                dict(state, front_online=True, registered=True, presence=True)
            )[3],
        )


class UpdateFlowTests(unittest.TestCase):
    def setUp(self):
        self.app = app.App.__new__(app.App)
        self.app.root = Mock()
        self.app.prefs = {"auto_update": Mock()}
        self.enabled = self.app.prefs["auto_update"].get
        self.enabled.return_value = False
        self.app.update_message = Mock()
        self.app.install = Mock()
        self.app.updates = Mock()
        self.app.updates.check_update.return_value = SimpleNamespace(version="1.3.0")
        self.app.closing = self.app.rolled_back = self.app.update_busy = False

        def immediate(operation, done, fail):
            try:
                result = asyncio.run(operation)
            except ValueError as exc:
                fail(str(exc))
            else:
                done(result)

        self.app.jobs = SimpleNamespace(submit=immediate)

    def test_manual_check_never_restarts_unprompted(self):
        self.enabled.return_value = True
        self.app.check()
        self.app.install.assert_not_called()
        self.assertEqual(self.app.release.version, "1.3.0")

    def test_automatic_updates_require_consent_and_skip_rollback(self):
        self.app.auto_update()
        self.app.updates.check_update.assert_not_called()
        self.enabled.return_value = True
        self.app.rolled_back = True
        self.app.auto_update()
        self.app.updates.check_update.assert_not_called()
        self.app.rolled_back = False
        self.app.auto_update()
        self.app.install.assert_called_once_with()
        self.app.root.after.assert_called_with(app.CHECK_INTERVAL, self.app.auto_update)

    def test_update_check_rechecks_consent_at_download_time(self):
        self.enabled.side_effect = [True, False]
        self.app.auto_update()
        self.app.updates.check_update.assert_called_once_with()
        self.app.install.assert_not_called()

    def test_failed_check_never_installs_stale_release(self):
        self.enabled.return_value = True
        self.app.release = object()
        self.app.updates.check_update.side_effect = ValueError("확인 실패")
        self.app.auto_update()
        self.assertIsNone(self.app.release)
        self.app.install.assert_not_called()
        self.app.update_message.assert_called_with("확인 실패", app.ALERT)

    def test_update_helper_success_exits_but_failure_keeps_app_running(self):
        self.app.release = SimpleNamespace(version="1.3.0")
        self.app.close = Mock()
        self.app.updates.install_update.side_effect = [ValueError("설치 실패"), None]
        app.App.install(self.app)
        self.assertFalse(self.app.installing)
        self.app.close.assert_not_called()
        app.App.install(self.app)
        self.app.close.assert_called_once_with(updated=True)


@unittest.skipUnless(sys.platform in {"win32", "darwin"}, "Native agent UI")
class ActionMenuTests(unittest.TestCase):
    def test_save_test_and_reopen_with_target_closed(self):
        folder = Path(self.enterContext(tempfile.TemporaryDirectory()))
        monitors = [(f"m{n}", f"Display {n}") for n in range(3)]
        entries = [
            (f"w{n}", f"Browser private test title 다시 선택 {n} · PID 123 / {n}")
            for n in range(3)
        ]
        apps = self.enterContext(
            patch.object(
                app.desktop, "window_catalog", return_value=(monitors, entries)
            )
        )
        react = self.enterContext(patch.object(app.desktop, "react", return_value=()))
        confirm = self.enterContext(
            patch.object(app.messagebox, "askokcancel", return_value=False)
        )

        def wait_until(done):
            end = time.monotonic() + 5
            while not done():
                self.assertLess(time.monotonic(), end)
                root.update()
                time.sleep(0.01)

        root = app.tk.Tk()
        root.withdraw()
        gui = app.App(root, folder, "test", Mock())
        try:
            gui.tabs.select(gui.behavior)
            gui.prefs["apply"].set(True)
            if sys.platform == "win32":
                self.assertFalse(gui.lock_if_blocked.get())
                self.assertTrue(gui.lock_check.instate(["!disabled"]))
                gui.lock_check.invoke()
                self.assertTrue(gui.draft().lock_if_blocked)
                gui.screen.current(list(app.SCREENS).index("none"))
                gui.edited()
                self.assertTrue(gui.lock_check.instate(["disabled"]))
                self.assertEqual(len(gui.test_buttons), 2)
            else:
                self.assertFalse(hasattr(gui, "lock_check"))
                self.assertEqual(len(gui.test_buttons), 1)
            gui.screen.current(list(app.SCREENS).index("windows"))
            gui.edited()
            if sys.platform == "win32":
                gui.fallback_check.invoke()
                self.assertFalse(gui.fallback.get())
                self.assertTrue(gui.lock_check.instate(["!disabled"]))
            wait_until(lambda: gui.apps_loaded)
            for i, (_, w, full, _) in enumerate(gui.rows):
                w.current(i + 1)
                full.set(i != 1)
            gui.test_button.invoke()
            confirm.assert_called_once()
            react.assert_not_called()
            confirm.return_value = True
            gui.test_button.invoke()
            wait_until(lambda: not gui.testing)
            targets = (("m0", "w0", True), ("m1", "w1", False), ("m2", "w2", True))
            self.assertEqual(react.call_args.kwargs["targets"], targets)
            self.assertTrue(react.call_args.kwargs["test"])
            self.assertEqual(
                react.call_args.kwargs["lock_if_blocked"], sys.platform == "win32"
            )
            self.assertFalse(gui.actions.enabled)
            gui.save_actions()
            self.assertEqual(gui.actions.targets, targets)
            self.assertNotIn("private test title", gui.pref_path.read_text("utf8"))
            gui.rows[1][1].current(1)
            gui.save_actions()
            self.assertEqual(gui.actions.targets, targets)
            self.assertFalse((folder / "agent.toml").exists())
        finally:
            gui.close()
        apps.return_value = (monitors, entries[:-1])
        root = app.tk.Tk()
        root.withdraw()
        gui = app.App(root, folder, "test", Mock())
        try:
            self.assertFalse(gui.apps_loaded)
            apps.assert_called_once()
            gui.tabs.select(gui.behavior)
            wait_until(lambda: gui.apps_loaded)
            self.assertEqual(gui.actions.targets, targets)
            self.assertIn("다시 선택", gui.rows[2][1].get())
            if sys.platform == "win32":
                self.assertTrue(gui.lock_if_blocked.get())
            with self.assertRaises(ValueError):
                gui.draft()
            react.assert_called_once()
        finally:
            gui.close()


class DelayedTestTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.object(app, "sys", SimpleNamespace(platform="win32")))
        self.confirm = self.enterContext(
            patch.object(app.messagebox, "askokcancel", return_value=True)
        )
        self.react = self.enterContext(
            patch.object(app.desktop, "react", return_value=())
        )
        gui = self.gui = app.App.__new__(app.App)
        gui.testing = gui.closing = gui.installing = False
        gui.receiver = gui.test_timer = None
        gui.test_buttons = [Mock(), Mock()]
        gui.action_note = Mock()
        gui.root = Mock()
        gui.jobs = Mock()
        gui.jobs.submit.side_effect = lambda operation, done, fail: done(
            asyncio.run(operation)
        )
        gui.draft = Mock(return_value=app.Actions(lock_if_blocked=True))

    def test_countdown_prevents_duplicate_tests_and_uses_preview(self):
        gui = self.gui
        gui.test(delay=5)
        self.assertIn("5초", self.confirm.call_args.args[1])
        self.assertIn("잠금 안 함", self.confirm.call_args.args[1])
        for button in gui.test_buttons:
            button.configure.assert_called_once_with(state="disabled")
        gui.test()
        self.confirm.assert_called_once()
        for remaining in range(5, 0, -1):
            self.react.assert_not_called()
            self.assertIn(
                f"{remaining}초", gui.action_note.config.call_args.kwargs["text"]
            )
            delay, callback, value = gui.root.after.call_args.args
            self.assertEqual(delay, 1000)
            callback(value)
        self.react.assert_called_once()
        self.assertTrue(self.react.call_args.kwargs["test"])
        self.assertTrue(self.react.call_args.kwargs["lock_if_blocked"])
        self.assertIsNone(gui.test_timer)
        self.assertFalse(gui.testing)
        for button in gui.test_buttons:
            button.configure.assert_called_with(state="normal")

    def test_countdown_cancelled_on_exit(self):
        gui = self.gui
        gui.test(delay=5)
        gui.close()
        gui.root.after_cancel.assert_called_once_with(gui.root.after.return_value)
        gui.jobs.submit.assert_not_called()
        self.react.assert_not_called()


class UIThreadTests(unittest.TestCase):
    def test_worker_only_dispatches_to_main_thread(self):
        jobs = app.Jobs()
        self.addCleanup(jobs.close)
        received = []
        jobs.submit(
            asyncio.to_thread(threading.get_ident),
            lambda worker: received.append((worker, threading.get_ident())),
            self.fail,
        ).result(5)
        self.assertEqual(received, [])
        jobs.drain()
        self.assertNotEqual(received[0][0], threading.get_ident())
        self.assertEqual(received[0][1], threading.get_ident())


class StateObserverTests(unittest.IsolatedAsyncioTestCase):
    @patch("doorwatch.desktop.react", return_value=())
    async def test_lock_requires_windows_red_and_screen_action(self, react):
        opted_in = app.Actions(enabled=True, fallback=False, lock_if_blocked=True)
        with patch.object(app, "sys", SimpleNamespace(platform="win32")):
            for event in ("gap", "person", "armed", "disarmed", "offline"):
                await opted_in.run(event, 1)
                self.assertEqual(
                    react.call_args.kwargs["lock_if_blocked"],
                    event in ("person", "gap"),
                )
            await app.Actions(True, "none", lock_if_blocked=True).run("person", 1)
            self.assertFalse(react.call_args.kwargs["lock_if_blocked"])
        with patch.object(app, "sys", SimpleNamespace(platform="darwin")):
            await opted_in.run("person", 1)
            self.assertFalse(react.call_args.kwargs["lock_if_blocked"])

    @patch("doorwatch.desktop.react", return_value=())
    async def test_switch_notify_focus_and_preview_are_independent(self, react):
        policy = app.Actions(True, "windows", True, 7, (("monitor", "editor", True),))
        for event in ("door", "green", "black", "yellow", "unknown"):
            await policy.run(event, 2)
        await app.Actions().run("gap", 1)
        await app.Actions(True, "none", False).run("person", 1)
        react.assert_not_called()
        for event in ("gap", "person", "armed", "disarmed", "offline"):
            await policy.run(event, 3)
            self.assertEqual(react.call_args.args, (event, 7))
            self.assertEqual(
                react.call_args.kwargs["screen"],
                "windows" if event in ("person", "gap") else "none",
            )
        await app.Actions().run("person", 2, test=True)
        self.assertTrue(react.call_args.kwargs["test"])

    async def test_receiver_publishes_state_then_disconnect(self):
        state = {
            "type": "state",
            "demo": False,
            "status": "clear",
            "mode": "armed",
            "armed": True,
        }

        async def handle(request):
            ws = web.WebSocketResponse()
            await ws.prepare(request)
            await ws.receive_json()
            await ws.send_json(state)
            await ws.close()
            return ws

        application = web.Application()
        application.router.add_get("/ws", handle)
        server = await self.enterAsyncContext(TestServer(application))
        config = AgentConfig(str(server.make_url("/ws").with_scheme("ws")), "unit")
        queue = asyncio.Queue()
        task = asyncio.create_task(app.run_agent(config, on_state=queue.put_nowait))
        try:
            async with asyncio.timeout(5):
                self.assertEqual(await queue.get(), state)
                self.assertIsNone(await queue.get())
        finally:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)
