"""Stamp a CI build or sign its installer and update archives. Never print the key."""

import hashlib
import json
import os
import re
import runpy
import sys
import zipfile
from pathlib import Path

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

ROOT = Path(__file__).resolve().parent.parent
TARGETS = ("windows-x64", "macos-arm64", "macos-x64")
INSTALLER = "DoorWatch-Setup-x64.exe"


def build_version():
    from tomllib import loads

    base = loads((ROOT / "pyproject.toml").read_text("utf-8"))["project"]["version"]
    major, minor, _ = base.split(".")
    number = int(os.environ["GITHUB_RUN_NUMBER"])
    if not 1 <= number <= 65535:
        raise ValueError("Build number is outside the supported range.")
    return f"{int(major)}.{int(minor)}.{number}"


def sign(folder: Path, version: str, key: Ed25519PrivateKey, public: bytes):
    if key.public_key().public_bytes_raw() != public:
        raise ValueError("Signing key does not match the embedded public key.")
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise ValueError("Invalid version.")
    targets = {}
    for target in TARGETS:
        name = f"DoorWatch-{target}.zip"
        archive = folder / name
        exe = (
            "DoorWatch/DoorWatch.exe"
            if target == "windows-x64"
            else "DoorWatch.app/Contents/MacOS/DoorWatch"
        )
        if not 0 < archive.stat().st_size <= 512 * 1024 * 1024:
            raise ValueError("Unexpected archive size.")
        with zipfile.ZipFile(archive) as package:
            if exe not in package.namelist() or package.testzip() is not None:
                raise ValueError(f"Invalid app archive for {target}")
        with archive.open("rb") as file:
            digest = hashlib.file_digest(file, "sha256").hexdigest()
        targets[target] = {
            "name": name,
            "size": archive.stat().st_size,
            "sha256": digest,
        }
    setup = folder / INSTALLER
    with setup.open("rb") as file:
        if file.read(2) != b"MZ" or not 0 < setup.stat().st_size <= 512 * 1024 * 1024:
            raise ValueError("Missing or invalid Windows installer.")
        file.seek(0)
        setup_hash = hashlib.file_digest(file, "sha256").hexdigest()
    body = {
        "format": 1,
        "repository": "Z3r0c0k3/DoorWatch",
        "version": version,
        "targets": targets,
        "installers": {
            "windows-x64": {
                "name": INSTALLER,
                "size": setup.stat().st_size,
                "sha256": setup_hash,
            }
        },
    }
    raw = (json.dumps(body, sort_keys=True, indent=2) + "\n").encode("ascii")
    (folder / "update.json").write_bytes(raw)
    (folder / "update.json.sig").write_bytes(key.sign(raw))


def main():
    version = build_version()
    if sys.argv[1:] == ["stamp"]:
        (ROOT / "doorwatch/version.py").write_text(
            f'VERSION = "{version}"\n', encoding="utf-8"
        )
    elif sys.argv[1:] == ["sign"]:
        pub = runpy.run_path(str(ROOT / "doorwatch/release_key.py"))["PUBLIC_KEY"]
        value = os.environ.pop("DOORWATCH_RELEASE_KEY", "")
        if not re.fullmatch("[0-9a-f]{64}", value):
            raise ValueError("Configure the repository signing secret.")
        sign(
            ROOT / "dist",
            version,
            Ed25519PrivateKey.from_private_bytes(bytes.fromhex(value)),
            pub,
        )
    else:
        raise SystemExit("Usage: release.py stamp|sign")
    print(version)


if __name__ == "__main__":
    main()
