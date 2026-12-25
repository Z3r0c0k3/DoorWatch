"""Stage an already authenticated release next to the running application.

The helper is a fixed OS command. No downloaded script, token, or interpolated
path becomes executable code. Application data always lives outside the bundle.
"""

import hashlib
import json
import os
import plistlib
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

from .paths import data_dir

_LAYOUT = "DoorWatch 설치 폴더를 확인하세요. 압축을 전용 폴더에 풀고 앱을 실행하세요."
_MODIFIED = (
    "앱 폴더에 변경되거나 추가된 파일이 있습니다. 별도 위치로 옮긴 뒤 다시 시도하세요."
)
_ARCHIVE = "업데이트 파일 형식이 올바르지 않습니다. 새 릴리스를 확인하세요."
_WRITE = "앱을 쓸 수 있는 폴더로 옮기고 여유 공간을 확인한 뒤 다시 시도하세요."


def _redirect(path: Path):
    return path.is_symlink() or path.is_junction()


def _validate_app(root: Path, mac: bool):
    if _redirect(root) or not root.is_dir():
        raise ValueError(_LAYOUT)
    if mac:
        contents = root / "Contents"
        binary = contents / "MacOS/DoorWatch"
        info = contents / "Info.plist"
        if (
            {p.name for p in root.iterdir()} != {"Contents"}
            or any(_redirect(p) for p in (contents, binary.parent, binary, info))
            or not binary.is_file()
            or not os.access(binary, os.X_OK)
            or not info.is_file()
        ):
            raise ValueError(_LAYOUT)
        with info.open("rb") as stream:
            metadata = plistlib.load(stream)
        if (
            not isinstance(metadata, dict)
            or metadata.get("CFBundleIdentifier") != "dev.doorwatch.desktop"
            or metadata.get("CFBundleExecutable") != "DoorWatch"
        ):
            raise ValueError(_LAYOUT)
        result = subprocess.run(
            ["/usr/bin/codesign", "--verify", "--deep", "--strict", str(root)],
            capture_output=True,
            check=False,
            timeout=60,
        )
        if result.returncode:
            raise ValueError(
                "macOS 앱 서명을 확인할 수 없습니다. 설치 파일을 확인하세요."
            )
        return

    # The old tree is removed only after successful relaunch. Never accept a
    # user's mixed folder, extra data files, junctions, or locally edited files.
    if {p.name for p in root.iterdir()} != {"DoorWatch.exe", "_internal"}:
        raise ValueError(_MODIFIED)
    files = {}
    inventory = root / "_internal/doorwatch-files.json"
    for path in root.rglob("*"):
        if _redirect(path):
            raise ValueError(_MODIFIED)
        if path.is_dir() or path == inventory:
            continue
        if not path.is_file():
            raise ValueError(_MODIFIED)
        with path.open("rb") as stream:
            files[path.relative_to(root).as_posix()] = hashlib.file_digest(
                stream, "sha256"
            ).hexdigest()
    if (
        "DoorWatch.exe" not in files
        or not inventory.is_file()
        or json.loads(inventory.read_text(encoding="utf-8")) != files
    ):
        raise ValueError(_MODIFIED)


def _install_root(exe: Path, mac: bool):
    if mac:
        if exe.parts[-4:] != ("DoorWatch.app", "Contents", "MacOS", "DoorWatch"):
            raise ValueError(_LAYOUT)
        if "AppTranslocation" in exe.parts:
            raise ValueError(
                "DoorWatch.app을 응용 프로그램 폴더로 옮긴 후 다시 실행하세요."
            )
        root = exe.parents[2]
    else:
        if exe.parts[-2:] != ("DoorWatch", "DoorWatch.exe"):
            raise ValueError(_LAYOUT)
        root = exe.parent
    _validate_app(root, mac)
    return root.resolve(strict=True)


def _extract(archive: Path, stage: Path, mac: bool):
    name = "DoorWatch.app" if mac else "DoorWatch"
    # Validate all paths before writing. macOS PyInstaller bundles use internal
    # relative links. Create links last, so no archive write can traverse one.
    links = []
    size = 0
    with zipfile.ZipFile(archive) as bundle:
        for item in bundle.infolist():
            parts = item.filename.removesuffix("/").split("/")
            size += item.file_size
            if (
                parts[0] != name
                or size > 2 * 1024**3
                or any(p in ("", ".", "..") or p.endswith((" ", ".")) for p in parts)
                or any(c in item.orig_filename for c in ("\\", ":", "\x00"))
            ):
                raise ValueError(_ARCHIVE)
            dest = stage.joinpath(*parts)
            if item.is_dir():
                dest.mkdir(parents=True, exist_ok=True)
                continue
            dest.parent.mkdir(parents=True, exist_ok=True)
            mode = item.external_attr >> 16
            if stat.S_ISLNK(mode):
                if not mac or item.file_size > 4096:
                    raise ValueError(_ARCHIVE)
                target = bundle.read(item).decode("utf-8")
                if not target or os.path.isabs(target):
                    raise ValueError(_ARCHIVE)
                links.append((dest, target))
                continue
            with bundle.open(item) as src, dest.open("xb") as out:
                shutil.copyfileobj(src, out)
            if mac:
                dest.chmod(0o755 if mode & 0o111 else 0o644)
        for dest, target in links:
            dest.symlink_to(target)
        for dest, _ in links:
            if not dest.resolve(strict=True).is_relative_to(stage / name):
                raise ValueError(_ARCHIVE)
    _validate_app(stage / name, mac)


# A private, randomly named sibling keeps directory renames on one volume.
# The original stays available until the replacement survives its first 8s.
_WINDOWS = r"""
$ErrorActionPreference = 'Stop'
$stage = $env:DW_STAGE
$base = [IO.Path]::GetDirectoryName($stage)
$app = [IO.Path]::Combine($base, 'DoorWatch')
$new = [IO.Path]::Combine($stage, 'DoorWatch')
$old = [IO.Path]::Combine($stage, 'previous')
$exe = [IO.Path]::Combine($app, 'DoorWatch.exe')
function Start-DoorWatchApp {
  $info = [Diagnostics.ProcessStartInfo]::new($exe)
  $info.WorkingDirectory = $base
  $info.UseShellExecute = $false
  return [Diagnostics.Process]::Start($info)
}
function Write-UpdateStatus([string]$message) {
  [IO.File]::AppendAllText($env:DW_LOG, ([DateTime]::Now.ToString('s') + ' ' + $message + [Environment]::NewLine))
}
function Move-UpdateFolder([string]$from, [string]$to) {
  for ($n = 0; $n -lt 80; $n++) {
    try { [IO.Directory]::Move($from, $to); return }
    catch { Start-Sleep -Milliseconds 250 }
  }
  throw 'Unable to move application'
}
if (-not [IO.Path]::IsPathRooted($stage) -or [IO.Path]::GetFileName($stage) -notlike '.doorwatch-update-*') { exit 1 }
$parent = Get-Process -Id ([int]$env:DW_PID) -ErrorAction SilentlyContinue
[IO.File]::WriteAllText([IO.Path]::Combine($stage, 'ready'), 'OK')
if ($parent -and -not $parent.WaitForExit(60000)) {
  Write-UpdateStatus 'Close DoorWatch and retry. Timed out waiting for exit.'
  exit 1
}
try {
  $stream = [IO.File]::OpenRead($exe)
  $sha = [Security.Cryptography.SHA256]::Create()
  try { $hash = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '') }
  finally { $stream.Dispose(); $sha.Dispose() }
} catch {
  Write-UpdateStatus 'Could not verify application. Check file permissions and retry.'
  exit 1
}
if ($hash -ne $env:DW_ORIGINAL) {
  Write-UpdateStatus 'Another installation changed the application. Update cancelled.'
  exit 1
}
try { Move-UpdateFolder $app $old } catch {
  Write-UpdateStatus 'Close other DoorWatch processes and retry. Application is busy.'
  exit 1
}
try {
  Move-UpdateFolder $new $app
  $child = Start-DoorWatchApp
  if ($child.WaitForExit(8000)) { throw 'Startup failed' }
} catch {
  Write-UpdateStatus ('Startup failed. Restoring original from ' + $old)
  if ([IO.Directory]::Exists($app)) { Move-UpdateFolder $app $new }
  Move-UpdateFolder $old $app
  $env:DOORWATCH_ROLLED_BACK = '1'
  Start-DoorWatchApp
  exit 1
}
Write-UpdateStatus 'Update installed.'
$registration = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\DoorWatchAgent'
try {
  if ((Test-Path -LiteralPath $registration) -and
      (Get-ItemProperty -LiteralPath $registration).InstallLocation -eq $app) {
    $version = [Diagnostics.FileVersionInfo]::GetVersionInfo($exe).ProductVersion
    Set-ItemProperty -LiteralPath $registration -Name DisplayVersion -Value $version
  }
} catch { Write-UpdateStatus 'Could not refresh Windows app metadata.' }
Remove-Item -LiteralPath $old -Recurse -Force
Remove-Item -LiteralPath ([IO.Path]::Combine($stage, 'ready'))
[IO.Directory]::Delete($stage)
"""

_MACOS = r"""
set -eu
case "$DW_STAGE" in /*/.doorwatch-update-*) ;; *) exit 1 ;; esac
cd "$DW_STAGE"
app=../DoorWatch.app
exe=$app/Contents/MacOS/DoorWatch
note() { printf '%s %s\n' "$(date)" "$1" >> "$DW_LOG"; }
printf 'OK' >ready
count=0
while kill -0 "$DW_PID" 2>/dev/null; do
  count=$((count + 1))
  if [ "$count" -gt 60 ]; then note 'Close DoorWatch and retry.'; exit 1; fi
  sleep 1
done
if [ "$(/usr/bin/shasum -a 256 "$exe" | cut -d ' ' -f 1)" != "$DW_ORIGINAL" ]; then
  note 'Another installation changed the application. Update cancelled.'
  exit 1
fi
mv "$app" previous || { note 'Unable to move application. Check permissions.'; exit 1; }
if mv DoorWatch.app "$app"; then
  (cd .. && exec ./DoorWatch.app/Contents/MacOS/DoorWatch) &
  child=$!
  sleep 8
  if kill -0 "$child" 2>/dev/null; then
    note 'Update installed.'
    rm -rf ./previous
    rm -f ./ready
    cd ..
    rmdir "$DW_STAGE"
    exit 0
  fi
  mv "$app" DoorWatch.app
fi
note "Startup failed. Restoring original from $DW_STAGE/previous"
mv previous "$app"
cd ..
export DOORWATCH_ROLLED_BACK=1
exec ./DoorWatch.app/Contents/MacOS/DoorWatch
"""


def _start_helper(stage: Path, log: Path, exe: Path, mac: bool):
    env = os.environ.copy()
    for key in list(env):
        if key.startswith("_PYI_"):
            del env[key]
    with exe.open("rb") as stream:
        original = hashlib.file_digest(stream, "sha256").hexdigest()
    env.update(
        DW_STAGE=str(stage),
        DW_PID=str(os.getpid()),
        DW_LOG=str(log),
        DW_ORIGINAL=original,
        PYINSTALLER_RESET_ENVIRONMENT="1",
    )
    if mac:
        command = ["/bin/sh", "-c", _MACOS]
    else:
        ps = (
            Path(os.environ["SystemRoot"])
            / "System32/WindowsPowerShell/v1.0/powershell.exe"
        )
        command = [str(ps), "-NoProfile", "-NonInteractive", "-Command", _WINDOWS]
    helper = subprocess.Popen(
        command,
        env=env,
        cwd=stage.parent,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        start_new_session=mac,
        creationflags=0 if mac else subprocess.CREATE_NO_WINDOW,
    )
    deadline = time.monotonic() + 12
    while not (stage / "ready").is_file():
        if helper.poll() is not None or time.monotonic() >= deadline:
            if helper.poll() is None:
                helper.kill()
                helper.wait()
            raise RuntimeError(
                "업데이트 도우미를 실행할 수 없습니다. 시스템 권한을 확인하세요."
            )
        time.sleep(0.1)


def prepare_install(archive: Path) -> None:
    """Return only when the verified release is staged and the app may exit."""
    if not getattr(sys, "frozen", False) or sys.platform not in {"win32", "darwin"}:
        raise RuntimeError("설치형 DoorWatch 앱에서 업데이트를 실행하세요.")
    if os.environ.get("DOORWATCH_ROLLED_BACK") == "1":
        raise RuntimeError(
            "이전 버전으로 복구했습니다. update.log를 확인한 뒤 앱을 다시 시작하세요."
        )
    mac = sys.platform == "darwin"
    stage = None
    try:
        root = _install_root(Path(sys.executable), mac)
        data = data_dir().resolve()
        if data.is_relative_to(root):
            raise ValueError(_LAYOUT)
        log = data / "update.log"
        with log.open("a", encoding="utf-8"):
            pass
        stage = Path(tempfile.mkdtemp(prefix=".doorwatch-update-", dir=root.parent))
        _extract(archive, stage, mac)
        _start_helper(stage, log, Path(sys.executable), mac)
        stage = None
    except (OSError, subprocess.TimeoutExpired):
        raise RuntimeError(_WRITE) from None
    except (
        zipfile.BadZipFile,
        json.JSONDecodeError,
        plistlib.InvalidFileException,
        UnicodeError,
    ):
        raise ValueError(_ARCHIVE) from None
    finally:
        if stage:
            shutil.rmtree(stage, ignore_errors=True)
