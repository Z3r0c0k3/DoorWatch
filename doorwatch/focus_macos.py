"""Select a running Mac app or an exact Accessibility window, never launch it."""

import ctypes as c
import json
import os
import subprocess
import time
from contextlib import ExitStack
from functools import cache
from types import SimpleNamespace

_SELF = "dev.doorwatch.desktop"
_LIST = """
ObjC.import("AppKit")
function run(argv) {
    const apps = ObjC.unwrap($.NSWorkspace.sharedWorkspace.runningApplications)
    const rows = []
    for (const app of apps) {
        if (app.activationPolicy !== 0) continue
        const id = ObjC.unwrap(app.bundleIdentifier)
        if (!id) continue
        const row = [ObjC.unwrap(app.localizedName) || id, id]
        if (argv.length) {
            if (!app.launchDate || !app.launchDate.timeIntervalSince1970) continue
            row.push(app.processIdentifier, Math.round(app.launchDate.timeIntervalSince1970 * 1000))
        }
        rows.push(row)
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


_SCREENS = """
ObjC.import("AppKit")
function run() {
    const screens = ObjC.unwrap($.NSScreen.screens)
    if (!screens.length) return "[]"
    const height = screens[0].frame.size.height
    const nativeFull = screens.length === 1 || !!$.NSScreen.screensHaveSeparateSpaces
    // NSScreen has an upward y-axis. AX positions start at the primary top left.
    function rect(f) {
        return [f.origin.x, height-f.origin.y-f.size.height, f.size.width, f.size.height]
    }
    return JSON.stringify(screens.slice(0,3).map(s => [
        ObjC.unwrap(s.deviceDescription.objectForKey("NSScreenNumber")),
        rect(s.frame), rect(s.visibleFrame), nativeFull
    ]))
}
"""
_PTR, _UINT, _LONG = c.c_void_p, c.c_uint32, c.c_long
_UTF8 = 0x08000100


@cache
def _native():
    """Load Apple frameworks lazily, including in a frozen agent."""
    lib = c.CDLL(
        "/System/Library/Frameworks/ApplicationServices.framework/ApplicationServices"
    )
    cf = c.CDLL("/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation")
    api = SimpleNamespace()

    def bind(library, name, result, *args):
        fn = getattr(library, name)
        fn.restype, fn.argtypes = result, args
        setattr(api, name, fn)

    bind(cf, "CFRelease", None, _PTR)
    bind(cf, "CFStringCreateWithCString", _PTR, _PTR, c.c_char_p, _UINT)
    bind(cf, "CFStringGetCString", c.c_bool, _PTR, _PTR, _LONG, _UINT)
    bind(cf, "CFUUIDCreateString", _PTR, _PTR, _PTR)
    bind(cf, "CFArrayGetCount", _LONG, _PTR)
    bind(cf, "CFArrayGetValueAtIndex", _PTR, _PTR, _LONG)
    bind(cf, "CFBooleanGetValue", c.c_bool, _PTR)
    api.true = _PTR.in_dll(cf, "kCFBooleanTrue").value
    api.false = _PTR.in_dll(cf, "kCFBooleanFalse").value
    bind(lib, "CGDisplayCreateUUIDFromDisplayID", _PTR, _UINT)
    bind(lib, "AXIsProcessTrusted", c.c_bool)
    bind(lib, "AXUIElementCreateApplication", _PTR, c.c_int)
    bind(lib, "AXUIElementCopyAttributeValue", c.c_int, _PTR, _PTR, _PTR)
    bind(lib, "AXUIElementSetAttributeValue", c.c_int, _PTR, _PTR, _PTR)
    bind(lib, "AXUIElementPerformAction", c.c_int, _PTR, _PTR)
    bind(lib, "AXUIElementSetMessagingTimeout", c.c_int, _PTR, c.c_float)
    bind(lib, "AXValueCreate", _PTR, _UINT, _PTR)
    bind(lib, "AXValueGetValue", c.c_bool, _PTR, _UINT, _PTR)
    # AX titles and list indexes change with tabs and activation. If the system
    # lacks this window-server bridge, fail closed instead of guessing by name.
    if hasattr(lib, "_AXUIElementGetWindow"):
        bind(lib, "_AXUIElementGetWindow", c.c_int, _PTR, _PTR)
    return api


def _string(ref):
    output = c.create_string_buffer(8192)
    if ref and _native().CFStringGetCString(ref, output, len(output), _UTF8):
        return output.value.decode("utf-8", errors="replace")
    return ""


def _displays():
    api = _native()
    result = {}
    for number, rect, work, native in json.loads(_run("JavaScript", _SCREENS)):
        uuid = api.CGDisplayCreateUUIDFromDisplayID(number)
        if not uuid:
            continue
        with ExitStack() as resources:
            resources.callback(api.CFRelease, uuid)
            label = api.CFUUIDCreateString(None, uuid)
            if label:
                resources.callback(api.CFRelease, label)
                key = _string(label)
                if key:
                    result[key] = (rect, work, native)
    return result


def monitors() -> list[tuple[str, str]]:
    return [
        (key, f"{n} · {int(rect[2])}×{int(rect[3])}")
        for n, (key, (rect, _, _)) in enumerate(_displays().items(), 1)
    ]


class _AX(ExitStack):
    """Own all temporary CF objects for one listing or presentation."""

    def __init__(self):
        super().__init__()
        self.api = _native()
        if not self.api.AXIsProcessTrusted():
            raise RuntimeError(_BLOCKED)
        if not hasattr(self.api, "_AXUIElementGetWindow"):
            raise RuntimeError("이 macOS에서는 개별 창을 구분할 수 없습니다.")
        self.keys = {}

    def own(self, ref):
        if not ref:
            raise RuntimeError(_BLOCKED)
        self.callback(self.api.CFRelease, ref)
        return ref

    def key(self, name):
        if name not in self.keys:
            self.keys[name] = self.own(
                self.api.CFStringCreateWithCString(None, name.encode(), _UTF8)
            )
        return self.keys[name]

    def get(self, obj, name):
        value = _PTR()
        if (
            self.api.AXUIElementCopyAttributeValue(obj, self.key(name), c.byref(value))
            or not value.value
        ):
            return None
        return self.own(value.value)

    def set(self, obj, name, value):
        if self.api.AXUIElementSetAttributeValue(obj, self.key(name), value):
            raise RuntimeError(_BLOCKED)

    def pair(self, window, field, kind, value=None):
        # AXPoint and AXSize both consist of two CGFloat components on arm64.
        if value is not None:
            pair = (c.c_double * 2)(*value)
            self.set(window, field, self.own(self.api.AXValueCreate(kind, pair)))
            return None
        pair = (c.c_double * 2)()
        ref = self.get(window, field)
        if not ref or not self.api.AXValueGetValue(ref, kind, pair):
            raise RuntimeError(_BLOCKED)
        return tuple(pair)

    def entries(self, wanted=None):
        for name, bundle, pid, start in json.loads(
            _run("JavaScript", _LIST, "windows")
        ):
            prefix = f"mac:{pid}:{start}:"
            if (
                bundle == _SELF
                or pid == os.getpid()
                or (
                    wanted is not None
                    and not any(key.startswith(prefix) for key in wanted)
                )
            ):
                continue
            app = self.own(self.api.AXUIElementCreateApplication(pid))
            self.api.AXUIElementSetMessagingTimeout(app, 0.25)
            windows = self.get(app, "AXWindows")
            if not windows:
                continue
            for i in range(self.api.CFArrayGetCount(windows)):
                window = self.api.CFArrayGetValueAtIndex(windows, i)
                number = _UINT()
                if (
                    self.api._AXUIElementGetWindow(window, c.byref(number))
                    or not number.value
                ):
                    continue
                key = prefix + str(number.value)
                if wanted is None or key in wanted:
                    yield key, name, pid, number.value, app, window

    def flag(self, window, name):
        ref = self.get(window, name)
        return self.api.CFBooleanGetValue(ref) if ref else None

    def raise_window(self, app, window):
        self.set(app, "AXFrontmost", self.api.true)
        if self.api.AXUIElementPerformAction(window, self.key("AXRaise")):
            raise RuntimeError(_BLOCKED)

    def place(self, app, window, display, full):
        bounds, work, native = display
        self.api.AXUIElementSetMessagingTimeout(window, 0.25)
        if self.flag(window, "AXMinimized"):
            self.set(window, "AXMinimized", self.api.false)
        was_full = self.flag(window, "AXFullScreen")
        if was_full:
            x, y, width, height = bounds
            left, top = self.pair(window, "AXPosition", 1)
            w, h = self.pair(window, "AXSize", 2)
            if full and x <= left + w / 2 < x + width and y <= top + h / 2 < y + height:
                self.raise_window(app, window)
                return
            # A window in a native fullscreen Space cannot change displays.
            self.set(window, "AXFullScreen", self.api.false)
            for _ in range(20):
                time.sleep(0.025)
                if self.flag(window, "AXFullScreen") is False:
                    break
            else:
                raise RuntimeError(_BLOCKED)
        x, y, width, height = work
        old_width, old_height = self.pair(window, "AXSize", 2)
        if full:
            size = width, height
        else:
            size = min(width, old_width), min(height, old_height)
            x += (width - size[0]) // 2
            y += (height - size[1]) // 2
        if old_width > width or old_height > height:
            self.pair(
                window, "AXSize", 2, (min(old_width, width), min(old_height, height))
            )
        self.pair(window, "AXPosition", 1, (x, y))
        if full:
            self.pair(window, "AXSize", 2, size)
            self.pair(window, "AXPosition", 1, (x, y))
        self.raise_window(app, window)
        for _ in range(6):
            left, top = self.pair(window, "AXPosition", 1)
            w, h = self.pair(window, "AXSize", 2)
            if full:
                # Enter native fullscreen only after reaching the right display.
                # With shared Spaces this would blank all the other displays,
                # so retain the work-area fit there and for non-native apps.
                if (
                    native
                    and was_full is not None
                    and x <= left + w / 2 < x + width
                    and y <= top + h / 2 < y + height
                ):
                    if self.flag(window, "AXFullScreen") is True:
                        return
                    try:
                        self.set(window, "AXFullScreen", self.api.true)
                        return
                    except RuntimeError:
                        native = False
                if (
                    left <= x + 2
                    and top <= y + 2
                    and left + w >= x + width - 2
                    and top + h >= y + height - 2
                ):
                    return
            elif x <= left + w / 2 < x + size[0] and y <= top + h / 2 < y + size[1]:
                return
            time.sleep(0.02)
        raise RuntimeError(_BLOCKED)


def windows() -> list[tuple[str, str]]:
    choices = []
    with _AX() as ax:
        for key, name, pid, number, _, window in ax.entries():
            title = " ".join(_string(ax.get(window, "AXTitle")).split())[:120]
            choices.append((key, f"{name} · {title} · PID {pid} / {number}"))
    return sorted(choices, key=lambda row: row[1].casefold())


def present(targets: list[tuple[str, str, bool]]) -> list[str]:
    if (
        not 1 <= len(targets) <= 3
        or len({t[0] for t in targets}) != len(targets)
        or len({t[1] for t in targets}) != len(targets)
        or any(type(t[2]) is not bool for t in targets)
    ):
        return ["모니터마다 서로 다른 창을 선택하세요."]
    errors = []
    try:
        displays = _displays()
        with _AX() as ax:
            wanted = {row[1] for row in targets}
            current = {
                key: (app, window) for key, _, _, _, app, window in ax.entries(wanted)
            }
            for index in reversed(range(len(targets))):
                monitor, window, full = targets[index]
                label = f"배치 {index + 1}"
                if monitor not in displays or window not in current:
                    errors.append(f"{label} · 모니터와 창을 다시 선택하세요.")
                    continue
                try:
                    ax.place(*current[window], displays[monitor], full)
                except RuntimeError:
                    errors.append(f"{label} · Mac 창 전환 또는 크기 조절 실패")
    except (RuntimeError, OSError, AttributeError, ValueError):
        return [_BLOCKED]
    return errors
