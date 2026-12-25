import ctypes
import os
import sys
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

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
                ),
            )
        )
        self.dll = self.enterContext(patch.object(ctypes, "windll", create=True))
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
