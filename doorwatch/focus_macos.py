"""Select an open Mac app by bundle ID without launching it or reading titles."""

import json
import subprocess

_SELF = "dev.doorwatch.desktop"
_LIST = """
ObjC.import("AppKit")
function run() {
    const apps = ObjC.unwrap($.NSWorkspace.sharedWorkspace.runningApplications)
    const rows = []
    for (const app of apps) {
        if (app.activationPolicy !== 0) continue
        const id = ObjC.unwrap(app.bundleIdentifier)
        if (id) rows.push([ObjC.unwrap(app.localizedName) || id, id])
    }
    return JSON.stringify(rows)
}
"""

# Resolve the process again at alert time. Never target an application by
# name with "activate", which can launch it after its last window closes.
_FOCUS = """
on run argv
    set targetID to item 1 of argv
    tell application "System Events"
        set matchesFound to (application processes whose bundle identifier is targetID and background only is false)
        if matchesFound is {} then return "missing"
        set targetProcess to item 1 of matchesFound
        tell targetProcess
            set frontmost to true
            repeat 10 times
                if frontmost then exit repeat
                delay 0.02
            end repeat
            if not frontmost then return "blocked"
            if not (exists window 1) then return "empty"
            tell window 1
                if exists attribute "AXMinimized" then
                    if value of attribute "AXMinimized" then set value of attribute "AXMinimized" to false
                end if
            end tell
            if frontmost then return "ok"
        end tell
    end tell
    return "blocked"
end run
"""
_BLOCKED = "Mac의 손쉬운 사용 및 자동화 권한을 확인하세요."


def _run(language, script, *args):
    try:
        return subprocess.run(
            ["/usr/bin/osascript", "-l", language, "-e", script, *args],
            check=True,
            timeout=5,
            capture_output=True,
            encoding="utf-8",
        ).stdout.strip()
    except (OSError, subprocess.SubprocessError, UnicodeError):
        raise RuntimeError(_BLOCKED) from None


def running_apps() -> list[tuple[str, str]]:
    try:
        rows = json.loads(_run("JavaScript", _LIST))
        apps = {key: name for name, key in rows if key and key != _SELF}
        return sorted(
            ((name, key) for key, name in apps.items()),
            key=lambda pair: pair[0].casefold(),
        )
    except (TypeError, ValueError):
        raise RuntimeError("실행 중인 앱 목록을 읽지 못했습니다.") from None


def focus_app(app_id: str) -> None:
    if (
        not isinstance(app_id, str)
        or not app_id
        or app_id == _SELF
        or app_id.startswith("-")
        or not app_id.isprintable()
    ):
        raise RuntimeError("전환할 앱을 다시 선택하세요.")
    status = _run("AppleScript", _FOCUS, app_id)
    if status == "missing":
        raise RuntimeError("선택한 앱을 먼저 실행하세요.")
    if status == "empty":
        raise RuntimeError("선택한 앱에 열린 창이 없습니다.")
    if status != "ok":
        raise RuntimeError(_BLOCKED)
