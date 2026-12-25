import json
import runpy
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

build = runpy.run_path(str(Path(__file__).resolve().parents[1] / "packaging/build.py"))


class PackageTests(unittest.TestCase):
    def test_release_platforms_match_archives(self):
        platform = build["platform_name"]
        self.assertEqual(platform("win32", "AMD64"), "windows-x64")
        self.assertEqual(platform("darwin", "x86_64"), "macos-x64")
        self.assertEqual(platform("darwin", "arm64"), "macos-arm64")
        with self.assertRaises(RuntimeError):
            platform("win32", "arm64")

    def test_windows_layout_inventory_and_modified_file(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        bundle = root / "DoorWatch"
        resources = bundle / "_internal"
        resources.mkdir(parents=True)
        (resources / "자료.txt").write_bytes(b"payload")
        (bundle / "DoorWatch.exe").write_bytes(b"binary")
        archive = root / "out.zip"
        build["archive_windows"](bundle, archive)
        exe = build["extract_update"](archive, root / "unpacked", mac=False)
        self.assertEqual(exe, root / "unpacked/DoorWatch/DoorWatch.exe")
        with ZipFile(archive) as z:
            self.assertEqual(
                set(z.namelist()),
                {
                    "DoorWatch/DoorWatch.exe",
                    "DoorWatch/_internal/자료.txt",
                    "DoorWatch/_internal/doorwatch-files.json",
                },
            )
        inventory = json.loads((exe.parent / build["INVENTORY"]).read_text("utf-8"))
        self.assertEqual(set(inventory), {"DoorWatch.exe", "_internal/자료.txt"})
        exe.write_bytes(b"modified")
        self.assertNotEqual(build["windows_inventory"](exe.parent), inventory)

    def test_private_data_and_unexpected_root_files_fail_the_build(self):
        bundle = Path(self.enterContext(tempfile.TemporaryDirectory()))
        folder = bundle / "_internal"
        folder.mkdir()
        (folder / "agent.toml").touch()
        with self.assertRaises(RuntimeError):
            build["check_tree"](bundle)
        (bundle / "DoorWatch.exe").touch()
        (bundle / "extra.txt").touch()
        with self.assertRaises(RuntimeError):
            build["windows_inventory"](bundle)
