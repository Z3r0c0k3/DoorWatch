import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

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
