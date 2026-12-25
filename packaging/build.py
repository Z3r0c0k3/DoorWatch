"""Build and smoke-test one native desktop distribution on its target OS."""

import argparse
import hashlib
import json
import os
import platform
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
INVENTORY = "_internal/doorwatch-files.json"
PRIVATE_FILES = {"server.toml", "agent.toml", "front.json", "front.pem", ".env"}
SERVER_ASSETS = {"models", "hub.html", "license-nanodet.txt"}
VISION_LIBRARIES = ("cv2", "numpy", "opencv", "libopencv", "libopenblas")


def platform_name(system: str, machine: str) -> str:
    key = (system, machine.lower())
    names = {
        ("win32", "amd64"): "windows-x64",
        ("win32", "x86_64"): "windows-x64",
        ("darwin", "x86_64"): "macos-x64",
        ("darwin", "arm64"): "macos-arm64",
    }
    if key not in names:
        raise RuntimeError(f"Unsupported build platform: {key}")
    return names[key]


def check_tree(bundle: Path) -> None:
    for entry in bundle.rglob("*"):
        name = entry.name.lower()
        if name in PRIVATE_FILES | {
            ".doorwatch",
            ".git",
            "toss-front",
            "front-portal",
        }:
            raise RuntimeError(f"Unexpected private file or directory: {entry.name}")
        if (
            name in SERVER_ASSETS
            or name.endswith(".onnx")
            or name.startswith(VISION_LIBRARIES)
        ):
            raise RuntimeError(f"Server resource collected into agent: {entry.name}")


def windows_inventory(bundle: Path) -> dict[str, str]:
    if {item.name for item in bundle.iterdir()} != {"DoorWatch.exe", "_internal"}:
        raise RuntimeError("Unexpected Windows package layout")
    files = {}
    for item in sorted(bundle.rglob("*")):
        relative = item.relative_to(bundle).as_posix()
        if item.is_symlink() or item.is_junction():
            raise RuntimeError("Windows packages must not contain links")
        if item.is_file() and relative != INVENTORY:
            with item.open("rb") as stream:
                files[relative] = hashlib.file_digest(stream, "sha256").hexdigest()
    return files


def archive_windows(bundle: Path, archive: Path) -> None:
    inventory = windows_inventory(bundle)
    (bundle / INVENTORY).write_text(
        json.dumps(inventory, ensure_ascii=False, sort_keys=True), encoding="utf-8"
    )
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as output:
        for relative in [*inventory, INVENTORY]:
            output.write(bundle / relative, f"DoorWatch/{relative}")


def archive_mac(bundle: Path, archive: Path) -> None:
    # PyInstaller signs nested binaries during collection. Seal the outer app
    # explicitly for each architecture and verify the same layout the updater reads.
    sign = "/usr/bin/codesign"
    ditto = "/usr/bin/ditto"
    verify = [sign, "--verify", "--deep", "--strict"]
    subprocess.run(
        [sign, "--force", "--sign", "-", "--timestamp=none", bundle], check=True
    )
    subprocess.run([*verify, bundle], check=True)
    subprocess.run(
        [ditto, "-c", "-k", "--norsrc", "--keepParent", bundle, archive], check=True
    )
    native = archive.parent / "native"
    subprocess.run([ditto, "-x", "-k", archive, native], check=True)
    subprocess.run([*verify, native / "DoorWatch.app"], check=True)


def extract_update(archive: Path, folder: Path, mac: bool) -> Path:
    # Exercise the real updater's path, inventory and code signature checks.
    from doorwatch.replacement import _extract

    folder.mkdir()
    _extract(archive, folder.resolve(), mac)
    if mac:
        return folder / "DoorWatch.app/Contents/MacOS/DoorWatch"
    return folder / "DoorWatch/DoorWatch.exe"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--zip-only", action="store_true", help="Skip Windows installer generation"
    )
    args = parser.parse_args()
    sys.path.insert(0, str(ROOT))
    target = platform_name(sys.platform, platform.machine())
    dist = ROOT / "dist"
    dist.mkdir(exist_ok=True)
    filename = f"DoorWatch-{target}.zip"
    with tempfile.TemporaryDirectory(prefix="build-", dir=dist) as directory:
        staging = Path(directory)
        output = staging / "output"
        archive = staging / filename
        unpacked = staging / "unpacked"
        subprocess.run(
            [
                sys.executable,
                "-m",
                "PyInstaller",
                "--distpath",
                output,
                "--workpath",
                staging / "work",
                ROOT / "packaging/DoorWatch.spec",
            ],
            cwd=ROOT,
            check=True,
        )
        windows = sys.platform == "win32"
        bundle = output / ("DoorWatch" if windows else "DoorWatch.app")
        installer = windows and not args.zip_only
        if installer:
            from build_installer import build_installer, prepare_uninstaller

            # Include the matching uninstaller in the update inventory too.
            prepare_uninstaller(bundle)
        check_tree(bundle)
        package = archive_windows if windows else archive_mac
        package(bundle, archive)
        executable = extract_update(archive, unpacked, not windows)
        # Run the archived agent without access to project-relative resources.
        empty = staging / "empty"
        empty.mkdir()
        subprocess.run([executable, "--self-test"], cwd=empty, check=True, timeout=75)
        if installer:
            build_installer(bundle, dist)
        os.replace(archive, dist / filename)
    print(f"Verified dist/{filename}")


if __name__ == "__main__":
    main()
