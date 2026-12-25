import json
import runpy
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch
from zipfile import ZipFile

build = runpy.run_path(str(Path(__file__).resolve().parents[1] / "packaging/build.py"))


class PackageTests(unittest.TestCase):
    def test_release_platforms_match_archives(self):
        platform = build["platform_name"]
        self.assertEqual(platform("win32", "AMD64"), "windows-x64")
        with self.assertRaises(RuntimeError):
            platform("darwin", "x86_64")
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

    def test_agent_rejects_vision_libraries_models_and_web_resources(self):
        for filename in (
            "cv2",
            "numpy.libs",
            "opencv_videoio_ffmpeg.dll",
            "libopencv.dylib",
            "models",
            "person.onnx",
            "hub.html",
        ):
            with (
                self.subTest(filename=filename),
                tempfile.TemporaryDirectory() as folder,
            ):
                bundle = Path(folder)
                (bundle / "_internal").mkdir()
                (bundle / "_internal" / filename).touch()
                with self.assertRaisesRegex(RuntimeError, "Server resource"):
                    build["check_tree"](bundle)

    def test_agent_recipe_excludes_server_code_and_detects_hook_injection(self):
        recipes = Path(__file__).resolve().parents[1] / "packaging"
        analyze = Mock()
        analyze.return_value.pure = [("doorwatch.agent", "agent.py", "PYMODULE")]
        api = {
            "SPECPATH": recipes,
            "Analysis": analyze,
            "PYZ": Mock(),
            "EXE": Mock(),
            "COLLECT": Mock(),
            "BUNDLE": Mock(),
        }
        with patch.object(sys, "platform", "darwin"):
            runpy.run_path(str(recipes / "DoorWatch.spec"), init_globals=api)
            kwargs = analyze.call_args.kwargs
            for name in ("doorwatch.server", "doorwatch.vision", "cv2", "numpy"):
                self.assertIn(name, kwargs["excludes"])
            self.assertEqual(
                kwargs["datas"], [(str(recipes / "doorwatch.png"), "doorwatch")]
            )
            analyze.return_value.pure.append(("numpy.linalg", "linalg.py", "PYMODULE"))
            with self.assertRaisesRegex(RuntimeError, "Server module"):
                runpy.run_path(str(recipes / "DoorWatch.spec"), init_globals=api)

    def test_windows_uninstaller_is_in_the_verified_update(self):
        def fake_pyinstaller(command, **kwargs):
            if "--distpath" in command:
                output = command[command.index("--distpath") + 1] / "DoorWatch"
                (output / "_internal").mkdir(parents=True)
                (output / "DoorWatch.exe").write_bytes(b"binary")

        installer = Mock()
        installer.prepare_uninstaller.side_effect = lambda bundle: (
            bundle / "_internal/uninstall.exe"
        ).write_bytes(b"uninstaller")
        for flags in ([], ["--zip-only"]):
            with (
                self.subTest(flags=flags),
                tempfile.TemporaryDirectory() as root,
                patch.dict(build["main"].__globals__, ROOT=Path(root)),
                patch.object(sys, "platform", "win32"),
                patch.object(sys, "argv", ["build.py", *flags]),
                patch.object(sys, "path", sys.path.copy()),
                patch.dict(sys.modules, {"build_installer": installer}),
                patch("platform.machine", return_value="AMD64"),
                patch("subprocess.run", side_effect=fake_pyinstaller),
                patch("builtins.print"),
            ):
                installer.reset_mock()
                build["main"]()
                archive = Path(root) / "dist/DoorWatch-windows-x64.zip"
                with ZipFile(archive) as packed:
                    inventory = json.loads(
                        packed.read("DoorWatch/" + build["INVENTORY"])
                    )
                self.assertEqual("_internal/uninstall.exe" in inventory, not flags)
                self.assertEqual(installer.build_installer.called, not flags)
                self.assertEqual(installer.prepare_uninstaller.called, not flags)
