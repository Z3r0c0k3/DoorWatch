import ctypes
import os
import sys
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, call, patch

from doorwatch import focus_windows as windows

EDITOR = r"C:\Apps\Editor.exe"


class WindowsFocusTests(unittest.TestCase):
    def setUp(self):
        self.gui = Mock(error=OSError)
        self.gui.EnumWindows.side_effect = lambda visit, arg: [
            visit(hwnd, arg) for hwnd in self.handles
        ]
        self.gui.GetWindowLong.return_value = 0
        self.gui.GetWindow.return_value = 0
        self.gui.IsIconic.return_value = False
        self.gui.GetForegroundWindow.return_value = 0
        self.handles = [10]
        self.process = Mock()
        self.process.GetWindowThreadProcessId.side_effect = lambda hwnd: (1, -hwnd)
        self.enterContext(
            patch.dict(
                sys.modules,
                win32gui=self.gui,
                win32process=self.process,
                win32con=SimpleNamespace(
                    GW_OWNER=4,
                    GWL_EXSTYLE=-20,
                    WS_EX_APPWINDOW=4,
                    WS_EX_TOOLWINDOW=1,
                    WS_EX_NOACTIVATE=2,
                    SW_RESTORE=9,
                    SW_MINIMIZE=6,
                    SW_MAXIMIZE=3,
                    GA_ROOT=2,
                    HWND_TOP=0,
                    SWP_ASYNCWINDOWPOS=16384,
                    SWP_NOOWNERZORDER=512,
                    SWP_SHOWWINDOW=64,
                ),
            )
        )
        self.dll = self.enterContext(patch.object(ctypes, "windll", create=True))
        self.dll.user32.SetThreadDpiAwarenessContext.return_value = -2
        self.image = self.enterContext(
            patch.object(windows, "_image", return_value=EDITOR)
        )
        self.cloaked = self.enterContext(
            patch.object(windows, "_cloaked", return_value=False)
        )
        self.enterContext(patch.object(windows.time, "sleep"))

    def test_enumerate_visible_windows_including_minimized_without_titles(self):
        self.handles = range(1, 11)
        self.gui.IsWindowVisible.side_effect = lambda h: h != 1
        self.gui.GetWindowTextLength.side_effect = lambda h: int(h != 2)
        self.gui.GetWindowLong.side_effect = lambda h, _: {3: 1, 4: 2}.get(h, 0)
        self.gui.GetWindow.side_effect = lambda h, _: int(h == 5)
        self.cloaked.side_effect = lambda h: h == 6
        self.process.GetWindowThreadProcessId.side_effect = lambda h: (
            1,
            os.getpid() if h == 7 else -h,
        )
        self.image.side_effect = [PermissionError(), EDITOR, EDITOR.lower()]
        self.gui.IsIconic.return_value = True
        self.assertEqual(windows.running_apps(), [("Editor", EDITOR)])
        self.assertEqual(self.image.call_count, 3)
        self.gui.GetWindowText.assert_not_called()
        self.gui.SetForegroundWindow.assert_not_called()

    def test_first_window_of_matching_executable_restored_and_activated(self):
        self.handles = [10, 11, 12]
        self.image.side_effect = [r"D:\Other\Editor.exe", EDITOR, EDITOR]
        self.gui.IsIconic.side_effect = [True, False]
        self.gui.GetForegroundWindow.side_effect = [10, 10, 11]
        windows.focus_app(EDITOR.lower())
        handle, mode = self.dll.user32.ShowWindowAsync.call_args.args
        self.assertEqual((handle.value, mode), (11, 9))
        self.gui.SetForegroundWindow.assert_called_once_with(11)

    def test_missing_target_does_not_activate_app_with_same_name(self):
        with self.assertRaisesRegex(RuntimeError, "선택한 앱"):
            windows.focus_app(r"D:\Other\Editor.exe")
        self.gui.SetForegroundWindow.assert_not_called()
        self.dll.user32.ShowWindowAsync.assert_not_called()

    def test_async_restore_itself_may_finish_activating_the_window(self):
        self.gui.IsIconic.side_effect = [True, False]
        self.gui.GetForegroundWindow.side_effect = [0, 0, 10]
        self.gui.SetForegroundWindow.side_effect = OSError()
        windows.focus_app(EDITOR)
        self.dll.user32.ShowWindowAsync.assert_called_once()

    def test_relative_executable_names_are_not_valid_targets(self):
        with self.assertRaisesRegex(RuntimeError, "다시 선택"):
            windows.focus_app("Editor.exe")
        self.gui.EnumWindows.assert_not_called()

    def test_foreground_denial_is_reported_even_when_api_returns_normally(self):
        for failure in [None, OSError("native details")]:
            self.gui.SetForegroundWindow.side_effect = failure
            with self.assertRaisesRegex(RuntimeError, "Windows") as caught:
                windows.focus_app(EDITOR)
            self.assertNotIn("native details", str(caught.exception))
        self.dll.user32.ShowWindowAsync.assert_not_called()

    def test_active_window_keeps_its_current_size(self):
        self.gui.GetForegroundWindow.return_value = 10
        windows.focus_app(EDITOR)
        self.gui.SetForegroundWindow.assert_not_called()
        self.dll.user32.ShowWindowAsync.assert_not_called()

    def test_focus_denial_after_async_position_may_be_transient(self):
        self.gui.GetForegroundWindow.side_effect = [17, 17, 10]
        self.gui.SetForegroundWindow.side_effect = OSError()
        windows._activate(10)
        self.gui.SetForegroundWindow.assert_called_once_with(10)

    def full_display(self):
        full = (-1920, 0, 0, 1080)
        work = (-1920, 0, 0, 1040)
        self.gui.GetForegroundWindow.return_value = 22
        self.gui.WindowFromPoint.return_value = 22
        self.gui.GetClassName.return_value = "Fullscreen"
        self.enterContext(patch.object(windows, "_frame", return_value=(full, full)))
        self.enterContext(
            patch.object(windows, "_displays", return_value={"game": (full, work)})
        )
        return full, work

    def test_only_minimize_unselected_foreground_on_the_requested_display(self):
        self.full_display()
        self.assertIsNone(
            windows.foreground_fullscreen([("elsewhere", "editor", True)])
        )
        self.assertIsNone(
            windows.foreground_fullscreen([("game", "win:-22:111:22", True)])
        )
        blocker = windows.foreground_fullscreen([("game", "editor", True)])
        self.gui.GetForegroundWindow.return_value = 12
        blocker.minimize()
        self.dll.user32.ShowWindowAsync.assert_not_called()
        self.gui.GetForegroundWindow.return_value = 22
        blocker.minimize()
        handle, command = self.dll.user32.ShowWindowAsync.call_args.args
        self.assertEqual((handle.value, command), (22, 6))
        self.gui.GetClassName.return_value = "WorkerW"
        self.assertIsNone(windows.foreground_fullscreen(()))

    def test_lock_only_with_opt_in_outside_tests_for_continued_obstruction(self):
        self.full_display()
        blocker = windows.foreground_fullscreen(())
        self.assertIn("전체화면", blocker.failure(False, False))
        self.assertIn("테스트", blocker.failure(True, True))
        self.gui.WindowFromPoint.side_effect = [22, 22, 10]
        self.assertIsNone(blocker.failure(True, False))
        self.gui.WindowFromPoint.side_effect = None
        self.gui.IsIconic.return_value = True
        self.assertIsNone(blocker.failure(True, False))
        self.gui.IsIconic.return_value = False
        lock = self.dll.user32.LockWorkStation
        lock.assert_not_called()
        self.assertIn("잠금을 요청", blocker.failure(True, False))
        lock.assert_called_once_with()
        lock.return_value = 0
        self.assertIn("실패", blocker.failure(True, False))

    def test_reused_handle_and_vanished_monitor_cannot_lock(self):
        self.full_display()
        blocker = windows.foreground_fullscreen(())
        self.process.GetWindowThreadProcessId.side_effect = lambda _: (1, 888)
        self.assertIsNone(blocker.failure(True, False))
        self.process.GetWindowThreadProcessId.side_effect = lambda _: (1, -22)
        with patch.object(windows, "_displays", return_value={}):
            self.assertIsNone(blocker.failure(True, False))
        self.dll.user32.LockWorkStation.assert_not_called()

    def test_minimized_to_maximized_requires_second_restore(self):
        full, work = self.full_display()
        self.gui.IsIconic.side_effect = [True, False]
        self.gui.GetWindowPlacement.side_effect = [(0, 3), (0, 1)]
        with patch.object(windows, "_activate"):
            windows._place(10, -10, (full, work), True)
        self.assertEqual(
            [c.args[1] for c in self.dll.user32.ShowWindowAsync.call_args_list], [9, 9]
        )

    def test_work_area_only_is_a_warning_not_a_reason_to_minimize_again(self):
        _, work = self.full_display()
        self.gui.GetWindowPlacement.return_value = (0, 1)
        self.gui.WindowFromPoint.return_value = 10
        with (
            patch.object(windows, "_frame", return_value=(work, work)),
            patch.object(windows, "_activate"),
            patch.object(windows, "_live", return_value=[("k", EDITOR, -10, 10)]),
        ):
            warnings = []
            self.assertEqual(
                windows.present([("game", "k", True)], warnings=warnings), []
            )
            self.assertIn("작업 표시줄", warnings[0])

    def test_two_identical_tabs_same_process_and_reused_pid(self):
        self.handles = [10, 11]
        self.gui.GetWindowText.return_value = "Secret browser tab"
        self.process.GetWindowThreadProcessId.side_effect = lambda _: (1, 55)
        with (
            patch.object(windows, "_started", return_value=777) as started,
            patch.object(windows, "_displays", return_value={"main": 1}),
            patch.object(windows, "_place") as place,
        ):
            choices = windows.windows()
            self.assertEqual(len({label for _, label in choices}), 2)
            self.assertTrue(
                all("PID 55" in label and "Secret" not in key for key, label in choices)
            )
            self.assertEqual(len({key for key, _ in choices}), 2)
            self.gui.GetWindowText.reset_mock()
            second = [("main", choices[1][0], True)]
            self.assertEqual(windows.present(second), [])
            place.assert_called_once_with(11, 55, 1, True)
            place.reset_mock()
            started.return_value = 778
            self.assertTrue(windows.present(second))
            started.return_value = 777
            self.handles = [10]
            self.assertTrue(windows.present(second))
            place.assert_not_called()
            self.gui.GetWindowText.assert_not_called()

    def test_three_targets_missing_display_and_rejected_duplicates(self):
        targets = [("one", "w1", True), ("two", "w2", False), ("three", "w3", True)]
        displays = {"one": 1, "two": 2, "three": 3}
        with (
            patch.object(windows, "_displays", return_value=displays),
            patch.object(
                windows,
                "_live",
                return_value=[
                    ("w1", EDITOR, 55, 10),
                    ("w2", EDITOR, 55, 11),
                    ("w3", EDITOR, 58, 12),
                ],
            ),
            patch.object(windows, "_place") as place,
        ):
            self.assertEqual(windows.present(targets), [])
            self.assertEqual(
                place.call_args_list,
                [call(12, 58, 3, True), call(11, 55, 2, False), call(10, 55, 1, True)],
            )
            place.reset_mock()
            del displays["two"]
            self.assertEqual(len(windows.present(targets)), 1)
            self.assertEqual(place.call_count, 2)
            place.reset_mock()
            for bad in (("d", "w1", True), ("one", "w4", True), ("d", "w4", 1)):
                self.assertTrue(windows.present([*targets[:2], bad]))
            self.assertTrue(windows.present([*targets, ("d", "w4", True)]))
            place.assert_not_called()

    def test_minimized_window_covers_negative_display_without_toggle(self):
        self.gui.IsIconic.side_effect = [True, False, False]
        self.gui.GetWindowPlacement.return_value = (0, 1)
        display = ((-1440, -100, 0, 800), (-1440, -100, 0, 760))
        outer = (0, 0, 600, 400)
        visible = (8, 0, 592, 392)
        with (
            patch.object(windows, "_activate") as activate,
            patch.object(
                windows, "_frame", side_effect=[(outer, visible), (outer, display[0])]
            ),
        ):
            windows._place(10, -10, display, True)
        self.dll.user32.ShowWindowAsync.assert_called_once()
        self.assertEqual(
            self.gui.SetWindowPos.call_args.args[2:6], (-1448, -100, 1456, 908)
        )
        activate.assert_called_once_with(10)

    def test_windowed_move_keeps_size_when_it_fits(self):
        self.gui.GetWindowPlacement.return_value = (0, 1)
        display = ((-1440, -100, 0, 800), (-1440, -100, 0, 760))
        original = (0, 0, 600, 400)
        moved = (-600, 0, 0, 400)
        with (
            patch.object(windows, "_activate"),
            patch.object(
                windows, "_frame", side_effect=[(original, original), (moved, moved)]
            ),
        ):
            windows._place(10, -10, display, False)
        self.assertEqual(self.gui.SetWindowPos.call_args.args[2:6], (-600, 0, 600, 400))
        self.dll.user32.ShowWindowAsync.assert_not_called()

    def test_monitor_sort_primary_first_and_limit_three(self):
        api = Mock(error=OSError)
        api.EnumDisplayMonitors.return_value = [(i, None, None) for i in (3, 1, 2, 4)]
        api.GetMonitorInfo.side_effect = lambda i: {
            "Flags": int(i == 3),
            "Device": str(i),
            "Monitor": (i * 800 - 2400, 0, i * 800 - 1600, 600),
            "Work": (i * 800 - 2400, 0, i * 800 - 1600, 560),
        }
        api.EnumDisplayDevices.side_effect = lambda d, i, f: SimpleNamespace(DeviceID=d)
        with patch.dict(sys.modules, win32api=api):
            self.assertEqual(
                windows.monitors(),
                [("3", "1 · 800×600"), ("1", "2 · 800×600"), ("2", "3 · 800×600")],
            )
