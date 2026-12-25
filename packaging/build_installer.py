"""Use NSIS to create a per-user setup and a version-matched uninstaller."""

import os
import runpy
import shutil
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
SETUP = "DoorWatch-Setup-x64.exe"
UNINSTALLER = "_internal/Uninstall.exe"


def compiler():
    candidates = [
        os.environ.get("MAKENSIS"),
        shutil.which("makensis"),
        Path(os.environ["ProgramFiles(x86)"]) / "NSIS" / "makensis.exe",
        Path(os.environ["ProgramFiles"]) / "NSIS" / "makensis.exe",
    ]
    for candidate in candidates:
        if candidate and Path(candidate).is_file():
            return str(Path(candidate).resolve())
    raise RuntimeError("Install NSIS 3 or set MAKENSIS to its makensis.exe.")


def compile_script(bundle, output, *defines):
    version = runpy.run_path(str(HERE.parent / "doorwatch/version.py"))["VERSION"]
    subprocess.run(
        [
            compiler(),
            "/V2",
            "/INPUTCHARSET",
            "UTF8",
            f"/DVersion={version}",
            f"/DPayload={bundle}",
            f"/DOutput={output}",
            *defines,
            HERE / "agent.nsi",
        ],
        cwd=HERE,
        check=True,
    )


def removal_script(bundle):
    # Compile an exact allowlist, never an uninstaller that wipes a directory.
    files = {UNINSTALLER, "_internal/doorwatch-files.json"}
    dirs = set()
    for path in bundle.rglob("*"):
        relative = path.relative_to(bundle).as_posix()
        if (
            path.is_symlink()
            or path.is_junction()
            or any(c in relative for c in '$"!\r\n*?')
        ):
            raise ValueError("Unsafe NSIS path")
        (dirs if path.is_dir() else files).add(relative)

    def command(verb, relative):
        name = relative.replace("/", "\\")
        return f'{verb} "$INSTDIR\\{name}"'

    lines = [command("Delete", name) for name in sorted(files)]
    lines.extend(command("RMDir", name) for name in sorted(dirs, reverse=True))
    return "\n".join(lines) + "\n"


def prepare_uninstaller(bundle: Path):
    # The ZIP updater replaces the uninstaller and its file list along with the agent.
    include = bundle.parent / "remove.nsh"
    include.write_text(removal_script(bundle), encoding="utf-8-sig")
    writer = bundle.parent / "write-uninstaller.exe"
    compile_script(bundle, writer, f"/DRemovalScript={include}")
    subprocess.run([writer, "/S"], check=True, timeout=60)
    if not (bundle / UNINSTALLER).is_file():
        raise RuntimeError("NSIS did not create the uninstaller")


def build_installer(bundle: Path, dist: Path):
    setup = bundle.parent / SETUP
    compile_script(bundle, setup)
    os.replace(setup, dist / SETUP)
    print(f"Created dist/{SETUP}")
