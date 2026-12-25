import hashlib
import json
import os
import plistlib
import stat
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from doorwatch import replacement


def windows_files(binary=b"release"):
    files = {"DoorWatch.exe": binary, "_internal/lib/core.dat": b"library"}
    files["_internal/doorwatch-files.json"] = json.dumps(
        {name: hashlib.sha256(content).hexdigest() for name, content in files.items()}
    ).encode()
    return files


class ReplacementTests(unittest.TestCase):
    def setUp(self):
        self.temp = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.archive = self.temp / "release.zip"
        self.stage = self.temp / ".doorwatch-update-test"
        self.stage.mkdir()
        self.app = self.temp / "DoorWatch"
        for name, content in windows_files(b"old-app").items():
            path = self.app / name
            path.parent.mkdir(exist_ok=True, parents=True)
            path.write_bytes(content)
        self.exe = self.app / "DoorWatch.exe"

    def package(self):
        with zipfile.ZipFile(self.archive, "w") as archive:
            for name, content in windows_files().items():
                archive.writestr(f"DoorWatch/{name}", content)

    def test_does_not_replace_source_or_different_layout(self):
        with (
            patch.object(sys, "frozen", False, create=True),
            self.assertRaises(RuntimeError),
        ):
            replacement.prepare_install(self.archive)
        for path in [self.temp / "DoorWatch.exe", self.app / "renamed.exe"]:
            with self.assertRaises(ValueError):
                replacement._install_root(path, False)
        self.assertEqual(replacement._install_root(self.exe, False), self.app)

    def test_blocks_changed_install_or_user_files(self):
        for name in ("agent.toml", "_internal/photos.png", "_internal/lib/core.dat"):
            file = self.app / name
            file.write_bytes(b"private")
            with self.assertRaises(ValueError):
                replacement._install_root(self.exe, False)
            self.assertEqual(file.read_bytes(), b"private")
            file.unlink()

    def test_windows_stage_verified_before_any_restart(self):
        self.package()
        replacement._extract(self.archive, self.stage, False)
        self.assertEqual(
            (self.stage / "DoorWatch/DoorWatch.exe").read_bytes(), b"release"
        )
        self.assertEqual(self.exe.read_bytes(), b"old-app")
        (self.stage / "DoorWatch/_internal/lib/core.dat").unlink()
        with self.assertRaises(ValueError):
            replacement._validate_app(self.stage / "DoorWatch", False)

    def test_rejects_unexpected_roots_and_unsafe_names(self):
        for name in (
            "../escape",
            "DoorWatch/../../escape",
            "/DoorWatch/file",
            "DoorWatch/.. /file",
            "DoorWatch/..\\escape",
            "DoorWatch/C:/folder",
            "DoorWatch/binary:stream",
            "other/DoorWatch.exe",
        ):
            with self.subTest(name=name), zipfile.ZipFile(self.archive, "w") as archive:
                archive.writestr(name, b"unsafe")
            with self.assertRaises(ValueError):
                replacement._extract(self.archive, self.stage, False)
            self.assertEqual(list(self.stage.iterdir()), [])
            self.assertFalse((self.temp / "escape").exists())

    def test_rejects_symlinks_on_windows_and_absolute_targets_on_mac(self):
        for root, mac in [("DoorWatch", False), ("DoorWatch.app", True)]:
            info = zipfile.ZipInfo(f"{root}/test")
            info.external_attr = (stat.S_IFLNK | 0o777) << 16
            with zipfile.ZipFile(self.archive, "w") as archive:
                archive.writestr(info, b"/outside")
            with self.assertRaises(ValueError):
                replacement._extract(self.archive, self.stage, mac)

    def test_mac_rejects_translocation_or_wrong_bundle(self):
        exe = Path("DoorWatch.app/Contents/MacOS/DoorWatch")
        with self.assertRaisesRegex(ValueError, "응용 프로그램"):
            replacement._install_root(self.temp / "AppTranslocation" / exe, True)
        app = self.temp / "DoorWatch.app"
        (self.temp / exe).parent.mkdir(parents=True)
        (self.temp / exe).write_bytes(b"app")
        (self.temp / exe).chmod(0o755)
        info = app / "Contents/Info.plist"
        info.write_bytes(plistlib.dumps({"CFBundleIdentifier": "unexpected"}))
        with self.assertRaises(ValueError):
            replacement._install_root(self.temp / exe, True)
        info.write_bytes(
            plistlib.dumps(
                {
                    "CFBundleIdentifier": "dev.doorwatch.desktop",
                    "CFBundleExecutable": "DoorWatch",
                }
            )
        )
        with patch.object(replacement.subprocess, "run") as verify:
            verify.return_value.returncode = 1
            with self.assertRaisesRegex(ValueError, "서명"):
                replacement._install_root(self.temp / exe, True)
            verify.return_value.returncode = 0
            self.assertEqual(replacement._install_root(self.temp / exe, True), app)

    def test_helper_error_never_removes_running_app_or_files(self):
        self.package()
        data = self.temp / "settings"
        data.mkdir()
        config = data / "agent.toml"
        config.write_bytes(b"unchanged")
        with (
            patch.object(sys, "frozen", True, create=True),
            patch.object(sys, "platform", "win32"),
            patch.object(sys, "executable", str(self.exe)),
            patch.object(replacement, "data_dir", return_value=data),
            patch.object(
                replacement,
                "_start_helper",
                side_effect=RuntimeError("helper unavailable"),
            ),
            self.assertRaisesRegex(RuntimeError, "helper unavailable"),
        ):
            replacement.prepare_install(self.archive)
        self.assertEqual(list(self.temp.glob(".doorwatch-update-*")), [self.stage])
        self.assertEqual(self.exe.read_bytes(), b"old-app")
        self.assertEqual(config.read_bytes(), b"unchanged")

    @unittest.skipIf(os.name == "nt", "Unix bundle symlinks")
    def test_rejects_relative_link_outside_app(self):
        link = zipfile.ZipInfo("DoorWatch.app/Contents/escape")
        link.external_attr = (stat.S_IFLNK | 0o777) << 16
        with zipfile.ZipFile(self.archive, "w") as archive:
            archive.writestr(link, b"../../../DoorWatch/DoorWatch.exe")
        with self.assertRaises(ValueError):
            replacement._extract(self.archive, self.stage, True)
