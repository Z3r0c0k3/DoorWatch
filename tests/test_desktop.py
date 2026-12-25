import subprocess
import sys
import threading
import unittest
from unittest.mock import Mock, patch

from doorwatch import desktop, focus_windows


class DesktopTests(unittest.TestCase):
    @patch.object(sys, "platform", "win32")
    def test_focus_only_and_disabled_actions(self):
        with patch.object(desktop, "_platform_apps") as module:
            app = module.return_value
            app.foreground_fullscreen.return_value = None
            app.present.return_value = []
            desktop.react(
                "gap", screen="windows", targets=(("m", "editor", True),), notify=False
            )
            app.present.assert_called_once_with([("m", "editor", True)], warnings=[])
            desktop.react("door", screen="none", notify=False)
            desktop.react("offline", screen="windows", notify=False)
            desktop.react("armed", screen="windows", notify=False)
            self.assertEqual(app.present.call_count, 1)
        self.client.Dispatch.assert_not_called()
        self.toasts.WindowsToaster.assert_not_called()
        desktop.react("person", screen="none", test=True)
        self.assertIn("테스트", self.toasts.Toast.return_value.text_fields[0])
        self.client.Dispatch.assert_not_called()

    @patch.object(sys, "platform", "darwin")
    def test_unavailable_app_only_falls_back_when_selected(self):
        with (
            patch.object(desktop, "_platform_apps") as module,
            patch.object(desktop, "_switch") as switch,
            patch.object(desktop, "_notify", return_value=None) as notify,
            self.assertLogs(desktop.logger, "WARNING"),
        ):
            module.return_value.present.side_effect = RuntimeError("private")
            for fallback in (False, True):
                issues = desktop.react(
                    "gap",
                    4,
                    screen="windows",
                    targets=(("m", "w", False),),
                    fallback=fallback,
                )
                self.assertTrue(issues)
                self.assertNotIn("private", str(issues))
                self.assertEqual(switch.call_count, int(fallback))
            switch.assert_called_once_with(4)
            self.assertEqual(notify.call_count, 2)

    @patch.object(sys, "platform", "win32")
    def test_motion_switches_and_uses_specific_local_notification(self):
        for event, expected in [
            ("door", "[Code Yellow] 문이 움직였습니다."),
            ("gap", "[Code Red] 문틈에 변화가 감지되었습니다."),
        ]:
            with self.subTest(event=event):
                self.client.reset_mock()
                self.toasts.reset_mock()
                desktop.react(event)
                self.assertEqual(
                    self.client.Dispatch.return_value.MinimizeAll.call_count,
                    int(event == "gap"),
                )
                self.toasts.WindowsToaster.return_value.show_toast.assert_called_once()
                self.assertEqual(self.toasts.Toast.return_value.text_fields, [expected])

    def setUp(self):
        self.detect = self.enterContext(
            patch.object(focus_windows, "foreground_fullscreen", return_value=None)
        )
        self.run = self.enterContext(patch.object(subprocess, "run"))
        self.com = Mock()
        self.client = Mock()
        self.toasts = Mock()
        self.enterContext(
            patch.dict(
                sys.modules,
                {
                    "pythoncom": self.com,
                    "win32com": Mock(client=self.client),
                    "win32com.client": self.client,
                    "windows_toasts": self.toasts,
                },
            )
        )

    @patch.object(sys, "platform", "win32")
    def test_exclusive_fullscreen_yields_then_target_is_presented_without_shell(self):
        blocker = self.detect.return_value = Mock()
        blocker.covering.side_effect = [True, False]
        blocker.failure.return_value = None
        targets = (("game", "picked", True),)
        with patch.object(
            focus_windows, "present", side_effect=[["retry"], []]
        ) as present:
            issues = desktop.react(
                "gap",
                screen="windows",
                targets=targets,
                fallback=True,
                lock_if_blocked=True,
            )
        self.assertFalse(issues)
        self.detect.assert_called_once_with(targets)
        self.assertEqual(blocker.minimize.call_count, 2)
        self.assertEqual(present.call_count, 2)
        blocker.failure.assert_called_once_with(True, False)
        self.client.Dispatch.assert_not_called()

    @patch.object(sys, "platform", "win32")
    def test_remaining_game_warns_even_on_test_and_retries_after_shell(self):
        blocker = self.detect.return_value = Mock()
        blocker.covering.return_value = True
        blocker.failure.return_value = "테스트 경고"
        with patch.object(focus_windows, "present", return_value=[]) as present:
            issues = desktop.react(
                "gap",
                screen="windows",
                targets=(("m", "k", True),),
                fallback=True,
                lock_if_blocked=True,
                test=True,
            )
        self.assertEqual(issues, ("테스트 경고",))
        blocker.failure.assert_called_once_with(True, True)
        self.client.Dispatch.return_value.MinimizeAll.assert_called_once()
        self.assertEqual(present.call_count, 3)
        self.assertIn("경고", self.toasts.Toast.return_value.text_fields[0])

    @patch.object(sys, "platform", "win32")
    def test_stale_window_only_retries_after_shell_never_locks(self):
        with patch.object(
            focus_windows, "present", return_value=["창 닫힘"]
        ) as present:
            issues = desktop.react(
                "gap",
                screen="windows",
                targets=(("m", "k", True),),
                fallback=True,
                lock_if_blocked=True,
                notify=False,
            )
        self.assertIn("창 닫힘", issues[0])
        self.assertEqual(present.call_count, 2)
        self.client.Dispatch.return_value.MinimizeAll.assert_called_once()
        self.toasts.WindowsToaster.assert_not_called()

    @patch.object(sys, "platform", "win32")
    def test_fullscreen_checked_even_on_shell_failure_outside_window_mode(self):
        blocker = self.detect.return_value = Mock()
        blocker.covering.return_value = False
        blocker.failure.return_value = "알림만"
        self.client.Dispatch.return_value.MinimizeAll.side_effect = OSError()
        issues = desktop.react("person", notify=False)
        self.assertIn("알림만", issues[0])
        blocker.failure.assert_called_once_with(False, False)
        self.toasts.WindowsToaster.assert_not_called()

    @patch.object(sys, "platform", "win32")
    def test_windows_repeat_only_minimizes(self):
        desktop.react("person")
        desktop.react("person")
        self.client.Dispatch.assert_called_with("Shell.Application")
        shell = self.client.Dispatch.return_value
        self.assertEqual(shell.MinimizeAll.call_count, 2)
        shell.UndoMinimizeAll.assert_not_called()
        shell.ToggleDesktop.assert_not_called()
        self.assertEqual(self.com.CoInitialize.call_count, 2)
        self.assertEqual(self.com.CoUninitialize.call_count, 2)
        self.assertEqual(
            self.toasts.WindowsToaster.return_value.show_toast.call_count, 2
        )

    @patch.object(sys, "platform", "win32")
    def test_failed_switch_still_notifies_and_releases_com(self):
        self.client.Dispatch.return_value.MinimizeAll.side_effect = OSError("No shell")
        with self.assertLogs(desktop.logger, "ERROR"):
            desktop.react("person")
        self.com.CoUninitialize.assert_called_once()
        self.toasts.WindowsToaster.return_value.show_toast.assert_called_once_with(
            self.toasts.Toast.return_value
        )

    @patch.object(sys, "platform", "darwin")
    def test_mac_uses_absolute_space_and_notifies_concurrently(self):
        ready = threading.Barrier(2, timeout=3)
        self.run.side_effect = lambda *args, **kwargs: ready.wait()
        with self.assertNoLogs(desktop.logger, "ERROR"):
            desktop.react("person", space=3)
        self.assertEqual(self.run.call_count, 2)
        scripts = [call.args[0][2] for call in self.run.call_args_list]
        self.assertIn(
            'tell application "System Events" to keystroke "3" using control down',
            scripts,
        )
        self.assertTrue(any("display notification" in script for script in scripts))

    @patch.object(sys, "platform", "darwin")
    def test_mac_invalid_space_still_notifies(self):
        for space in (0, 10, True, "1"):
            with self.subTest(space=space), self.assertLogs(desktop.logger, "ERROR"):
                self.run.reset_mock()
                desktop.react("person", space)
                self.run.assert_called_once()
                self.assertIn("display notification", self.run.call_args.args[0][2])

    @patch.object(sys, "platform", "win32")
    def test_windows_auto_mode_notifies_without_switching(self):
        desktop.react("armed", owner_name="테스트")
        self.assertEqual(
            self.toasts.Toast.return_value.text_fields,
            ["[경계 활성화] 테스트님 환영합니다."],
        )
        desktop.react("disarmed")
        self.assertIn("[경계 해제]", self.toasts.Toast.return_value.text_fields[0])
        self.assertEqual(
            self.toasts.WindowsToaster.return_value.show_toast.call_count, 2
        )
        self.client.Dispatch.assert_not_called()

    @patch.object(sys, "platform", "darwin")
    def test_mac_mode_display_name_is_an_argument_and_never_script(self):
        name = 'Example " & return & " text'
        desktop.react("armed", owner_name=name)
        self.run.assert_called_once()
        binary, option, script, message = self.run.call_args.args[0]
        self.assertEqual((binary, option), ("/usr/bin/osascript", "-e"))
        self.assertIn("display notification", script)
        self.assertNotIn(name, script)
        self.assertNotIn("keystroke", script)
        self.assertEqual(message, f"[경계 활성화] {name}님 환영합니다.")

    @patch.object(sys, "platform", "win32")
    def test_offline_notifies_only(self):
        desktop.react("offline")
        self.client.Dispatch.assert_not_called()
        self.toasts.WindowsToaster.return_value.show_toast.assert_called_once()
        self.assertIn("연결", self.toasts.Toast.return_value.text_fields[0])

    @patch.object(sys, "platform", "win32")
    def test_failed_banner_does_not_prevent_switch(self):
        self.toasts.WindowsToaster.side_effect = OSError("Notifications unavailable")
        with self.assertLogs(desktop.logger, "ERROR"):
            desktop.react("person")
        self.client.Dispatch.return_value.MinimizeAll.assert_called_once()

    def test_unknown_event_and_platform_have_no_effect(self):
        with (
            self.assertLogs(desktop.logger, "WARNING"),
            patch.object(sys, "platform", "darwin"),
        ):
            desktop.react("restore")
        with (
            self.assertLogs(desktop.logger, "ERROR"),
            patch.object(sys, "platform", "linux"),
        ):
            desktop.react("person")
        self.run.assert_not_called()
        self.client.Dispatch.assert_not_called()
        self.toasts.WindowsToaster.assert_not_called()
