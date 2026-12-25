import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, call, patch

from doorwatch import focus_macos as mac


class MacFocusTests(unittest.TestCase):
    @patch.object(subprocess, "run")
    def test_list_excludes_self_and_uses_ids_not_window_titles(self, run):
        run.return_value.stdout = json.dumps(
            [
                ["DoorWatch", "dev.doorwatch.desktop"],
                ["메모", "com.apple.Notes"],
                ["메모", "com.apple.Notes"],
                ["TextEdit", "com.apple.TextEdit"],
            ]
        )
        self.assertEqual(
            mac.running_apps(),
            [("TextEdit", "com.apple.TextEdit"), ("메모", "com.apple.Notes")],
        )
        self.assertEqual(run.call_args.args[0][-1], mac._LIST)

    @patch.object(subprocess, "run")
    def test_selector_is_passed_as_data_and_only_running_processes_are_targeted(
        self, run
    ):
        app_id = 'example." & return & "'
        run.return_value.stdout = "ok\n"
        mac.focus_app(app_id)
        command = run.call_args.args[0]
        self.assertEqual(command[-1], app_id)
        self.assertNotIn(app_id, command[-2])
        self.assertIn("application processes", command[-2])
        self.assertNotIn("activate", command[-2])

    @patch.object(subprocess, "run")
    def test_no_self_target_and_reports_missing_empty_and_failed_requests(self, run):
        for invalid in ("", "dev.doorwatch.desktop", "-e", "x\0"):
            with self.assertRaises(RuntimeError):
                mac.focus_app(invalid)
        run.assert_not_called()
        for status in ("missing", "empty", "blocked", ""):
            run.return_value.stdout = status
            with self.assertRaises(RuntimeError):
                mac.focus_app("com.apple.TextEdit")
        run.side_effect = subprocess.TimeoutExpired("private", timeout=5)
        with self.assertRaises(RuntimeError) as error:
            mac.focus_app("com.apple.TextEdit")
        self.assertNotIn("private", str(error.exception))

    @unittest.skipUnless(sys.platform == "darwin", "Requires macOS AppKit")
    def test_native_listing_and_compile_without_switching(self):
        self.assertIsInstance(mac.running_apps(), list)
        self.assertIsInstance(mac.monitors(), list)
        self.assertTrue(hasattr(mac._native(), "_AXUIElementGetWindow"))
        rows = json.loads(mac._run("JavaScript", mac._LIST, "windows"))
        for _, _, pid, created in rows:
            self.assertGreater(pid, 0)
            self.assertGreater(created, 0)
        # Hosted runners normally lack Accessibility authorization.
        if mac._native().AXIsProcessTrusted():
            self.assertIsInstance(mac.windows(), list)
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(
                [
                    "/usr/bin/osacompile",
                    "-o",
                    Path(tmp) / "focus.scpt",
                    "-e",
                    mac._FOCUS,
                ],
                check=True,
                timeout=15,
            )

    def test_multi_window_ids_use_process_start_and_window_number(self):
        api = Mock()
        api.CFArrayGetCount.return_value = 2
        api.CFArrayGetValueAtIndex.side_effect = lambda _, i: i + 1

        def number(window, out):
            out._obj.value = window + 10
            return 0

        api._AXUIElementGetWindow.side_effect = number
        with (
            patch.object(mac, "_native", return_value=api),
            patch.object(
                mac, "_run", return_value=json.dumps([["Editor", "bundle", 42, 1234]])
            ) as run,
            patch.object(mac, "_string", return_value="Sensitive title"),
            patch.object(mac._AX, "get", return_value=123) as get,
            patch.object(mac._AX, "place") as place,
            patch.object(mac, "_displays", return_value={"left": 1}),
        ):
            choices = mac.windows()
            self.assertEqual(
                {key for key, _ in choices}, {"mac:42:1234:11", "mac:42:1234:12"}
            )
            self.assertEqual(len({label for _, label in choices}), 2)
            self.assertTrue(all("PID 42" in label for _, label in choices))
            get.reset_mock()
            target = [("left", "mac:42:1234:12", True)]
            self.assertEqual(mac.present(target), [])
            place.assert_called_once_with(
                api.AXUIElementCreateApplication.return_value, 2, 1, True
            )
            self.assertTrue(all(c.args[1] != "AXTitle" for c in get.call_args_list))
            place.reset_mock()
            run.return_value = json.dumps([["Editor", "bundle", 42, 1235]])
            self.assertTrue(mac.present(target))
            place.assert_not_called()

    def test_placement_restores_minimized_and_resizes_with_shared_spaces(self):
        display = ((-1200, -60, 1200, 900), (-1200, -40, 1200, 840), False)
        api = Mock()
        api.AXUIElementPerformAction.return_value = 0
        with (
            patch.object(mac, "_native", return_value=api),
            mac._AX() as ax,
            patch.object(ax, "flag", side_effect=[True, False]),
            patch.object(ax, "set") as set_value,
            patch.object(
                ax,
                "pair",
                side_effect=[(640, 480), None, None, None, (-1200, -40), (1200, 840)],
            ) as pair,
        ):
            ax.place(5, 6, display, True)
            self.assertEqual(
                set_value.call_args_list,
                [call(6, "AXMinimized", api.false), call(5, "AXFrontmost", api.true)],
            )
            self.assertIn(call(6, "AXPosition", 1, (-1200, -40)), pair.call_args_list)
            self.assertIn(call(6, "AXSize", 2, (1200, 840)), pair.call_args_list)
            api.AXUIElementPerformAction.assert_called_once()

    def test_native_fullscreen_only_after_move_and_never_toggles(self):
        display = ((-1200, -60, 1200, 900), (-1200, -40, 1200, 840), True)
        api = Mock()
        api.AXUIElementPerformAction.return_value = 0
        with (
            patch.object(mac, "_native", return_value=api),
            mac._AX() as ax,
            patch.object(ax, "flag", side_effect=[False, False, False, False, True]),
            patch.object(ax, "set") as set_value,
            patch.object(
                ax,
                "pair",
                side_effect=[
                    (640, 480),
                    None,
                    None,
                    None,
                    (-1200, -40),
                    (1200, 840),
                    (-1200, -60),
                    (1200, 900),
                ],
            ) as pair,
        ):
            ax.place(5, 6, display, True)
            self.assertEqual(
                set_value.call_args_list[-1], call(6, "AXFullScreen", api.true)
            )
            self.assertIn(call(6, "AXPosition", 1, (-1200, -40)), pair.call_args_list)
            set_value.reset_mock()
            pair.reset_mock()
            ax.place(5, 6, display, True)
            set_value.assert_called_once_with(5, "AXFrontmost", api.true)
            self.assertEqual(pair.call_count, 2)

    def test_rejected_native_fullscreen_retains_window_cover(self):
        display = ((0, 0, 1600, 900), (0, 30, 1600, 870), True)
        api = Mock()
        api.AXUIElementPerformAction.return_value = 0
        with (
            patch.object(mac, "_native", return_value=api),
            mac._AX() as ax,
            patch.object(ax, "flag", return_value=False),
            patch.object(ax, "set", side_effect=[None, RuntimeError]),
            patch.object(
                ax,
                "pair",
                side_effect=[(800, 600), None, None, None, (0, 30), (1600, 870)],
            ) as pair,
        ):
            ax.place(5, 6, display, True)
            self.assertIn(call(6, "AXSize", 2, (1600, 870)), pair.call_args_list)

    def test_invalid_layout_or_permissions_cannot_mutate_windows(self):
        api = Mock()
        api.AXIsProcessTrusted.return_value = False
        with (
            patch.object(mac, "_native", return_value=api),
            patch.object(mac, "_displays", return_value={"A": 1, "B": 2}),
            patch.object(mac._AX, "place") as place,
        ):
            self.assertTrue(mac.present([("A", "win", True), ("B", "win", False)]))
            errors = mac.present([("A", "win", True)])
            self.assertIn("권한", errors[0])
            place.assert_not_called()
