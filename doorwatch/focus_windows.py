"""Move only the selected Win32 windows. Read titles only for the local picker."""

import ctypes
import ntpath
import os
import time
from contextlib import contextmanager
from ctypes import wintypes
from dataclasses import dataclass


def _image(pid):
    import win32api
    import win32con

    handle = win32api.OpenProcess(
        win32con.PROCESS_QUERY_LIMITED_INFORMATION, False, pid
    )
    try:
        size = ctypes.c_ulong(32768)
        path = ctypes.create_unicode_buffer(size.value)
        if ctypes.windll.kernel32.QueryFullProcessImageNameW(
            ctypes.c_void_p(int(handle)), 0, path, ctypes.byref(size)
        ):
            return path.value
        return ""
    finally:
        handle.Close()


def _cloaked(hwnd):
    # Windows reports windows on other virtual desktops as visible but cloaked.
    flags = ctypes.c_ulong()
    ctypes.windll.dwmapi.DwmGetWindowAttribute(
        ctypes.c_void_p(hwnd), 14, ctypes.byref(flags), ctypes.sizeof(flags)
    )  # DWMWA_CLOAKED
    return bool(flags.value)


def _handles():
    import win32con as con
    import win32gui as gui
    import win32process

    windows = []
    images = {}

    def collect(hwnd, _):
        try:
            if not gui.IsWindowVisible(hwnd) or not gui.GetWindowTextLength(hwnd):
                return
            style = gui.GetWindowLong(hwnd, con.GWL_EXSTYLE)
            if style & (con.WS_EX_TOOLWINDOW | con.WS_EX_NOACTIVATE):
                return
            if not style & con.WS_EX_APPWINDOW and gui.GetWindow(hwnd, con.GW_OWNER):
                return
            _, pid = win32process.GetWindowThreadProcessId(hwnd)
            if pid == os.getpid() or not gui.IsWindowEnabled(hwnd) or _cloaked(hwnd):
                return
            if pid not in images:
                images[pid] = _image(pid)
            path = images[pid]
            # Shared UWP hosts are not a stable identifier for an individual app.
            if path and ntpath.basename(path).lower() != "applicationframehost.exe":
                windows.append((path, pid, hwnd))
        except (gui.error, OSError):
            pass  # A window may close or belong to a process we cannot query.

    try:
        gui.EnumWindows(collect, None)
    except (gui.error, OSError):
        raise RuntimeError("실행 중인 앱 목록을 읽지 못했습니다.") from None
    return windows


def _windows():
    by_path = {}
    for path, _, hwnd in _handles():
        by_path.setdefault(ntpath.normcase(path), (path, hwnd))
    return by_path


def running_apps() -> list[tuple[str, str]]:
    return sorted(
        [
            (ntpath.splitext(ntpath.basename(path))[0], path)
            for path, _ in _windows().values()
        ],
        key=lambda pair: pair[0].casefold(),
    )


def focus_app(app_id: str) -> None:
    if not isinstance(app_id, str) or not ntpath.isabs(app_id):
        raise RuntimeError("전환할 앱을 다시 선택하세요.")
    target = _windows().get(ntpath.normcase(app_id))
    if target is None:
        raise RuntimeError("선택한 앱의 창을 이 데스크톱에서 열어 주세요.")
    _activate(target[1])


def _activate(hwnd):
    import win32con
    import win32gui as gui

    try:
        restoring = gui.IsIconic(hwnd)
        if restoring:
            ctypes.windll.user32.ShowWindowAsync(
                ctypes.c_void_p(hwnd), win32con.SW_RESTORE
            )
        # SWP_ASYNCWINDOWPOS may still be queued when Windows first denies focus.
        # Wait for the real outcome and allow one retry after the transition.
        for attempt in range(20):
            if gui.GetForegroundWindow() == hwnd and not gui.IsIconic(hwnd):
                return
            if attempt in (0, 9):
                try:
                    gui.SetForegroundWindow(hwnd)
                except (gui.error, OSError):
                    pass
            time.sleep(0.015)
    except (gui.error, OSError):
        pass
    raise RuntimeError("Windows에서 선택한 창을 앞으로 가져오지 못했습니다.")


def _started(pid):
    import win32api
    import win32con

    process = win32api.OpenProcess(
        win32con.PROCESS_QUERY_LIMITED_INFORMATION, False, pid
    )
    try:
        times = [ctypes.c_ulonglong() for _ in range(4)]
        if not ctypes.windll.kernel32.GetProcessTimes(
            ctypes.c_void_p(int(process)), *(ctypes.byref(t) for t in times)
        ):
            raise OSError
        return times[0].value
    finally:
        process.Close()


def _live():
    import win32gui as gui

    starts = {}
    for path, pid, hwnd in _handles():
        try:
            if pid not in starts:
                starts[pid] = _started(pid)
        except (OSError, gui.error):
            continue
        yield f"win:{pid}:{starts[pid]}:{hwnd}", path, pid, hwnd


def windows() -> list[tuple[str, str]]:
    import win32gui as gui

    choices = []
    for key, path, pid, hwnd in _live():
        try:
            title = " ".join(gui.GetWindowText(hwnd).split())[:120]
        except (OSError, gui.error):
            continue
        name = ntpath.splitext(ntpath.basename(path))[0]
        choices.append((key, f"{name} · {title} · PID {pid} / {hwnd:X}"))
    return sorted(choices, key=lambda item: item[1].casefold())


@contextmanager
def _physical_pixels():
    # Keep monitor and window rectangles in the same coordinate system across
    # mixed-DPI monitors without changing Tk's process/thread DPI settings.
    set_context = ctypes.windll.user32.SetThreadDpiAwarenessContext
    set_context.restype = ctypes.c_void_p
    old = set_context(ctypes.c_void_p(-4))  # PER_MONITOR_AWARE_V2
    try:
        yield
    finally:
        if old:
            set_context(ctypes.c_void_p(old))


def _displays():
    import win32api

    items = []
    for handle, _, _ in win32api.EnumDisplayMonitors():
        info = win32api.GetMonitorInfo(handle)
        name = info["Device"]
        try:
            # Monitor device interface survives layout/primary display changes.
            key = win32api.EnumDisplayDevices(name, 0, 1).DeviceID or name
        except (win32api.error, OSError):  # Virtual displays may not have an EDID.
            key = name
        items.append((not bool(info["Flags"] & 1), info["Monitor"], key, info["Work"]))
    return {key: (rect, work) for _, rect, key, work in sorted(items)[:3]}


def monitors() -> list[tuple[str, str]]:
    with _physical_pixels():
        return [
            (key, f"{number} · {r - l}×{b - t}")
            for number, (key, ((l, t, r, b), _)) in enumerate(_displays().items(), 1)
        ]


def _frame(hwnd):
    import win32gui as gui

    outer = gui.GetWindowRect(hwnd)
    rect = wintypes.RECT()
    if (
        ctypes.windll.dwmapi.DwmGetWindowAttribute(
            ctypes.c_void_p(hwnd), 9, ctypes.byref(rect), ctypes.sizeof(rect)
        )
        == 0
    ):  # DWMWA_EXTENDED_FRAME_BOUNDS excludes invisible resize borders.
        return outer, (rect.left, rect.top, rect.right, rect.bottom)
    return outer, outer


def _covers(frame, rect):
    return (
        frame[0] <= rect[0] + 2
        and frame[1] <= rect[1] + 2
        and frame[2] >= rect[2] - 2
        and frame[3] >= rect[3] - 2
    )


def _visible_at_center(hwnd, rect):
    import win32con as con
    import win32gui as gui

    x, y, r, b = rect
    top = gui.WindowFromPoint(((x + r) // 2, (y + b) // 2))
    return top == hwnd or bool(top and gui.GetAncestor(top, con.GA_ROOT) == hwnd)


@dataclass(frozen=True)
class Fullscreen:
    """Only operate on the original foreground window, on its original display."""

    hwnd: int
    pid: int
    display: str

    def covering(self):
        import win32gui as gui
        import win32process

        try:
            if (
                win32process.GetWindowThreadProcessId(self.hwnd)[1] != self.pid
                or not gui.IsWindowVisible(self.hwnd)
                or gui.IsIconic(self.hwnd)
                or _cloaked(self.hwnd)
            ):
                return False
            with _physical_pixels():
                bounds = _displays().get(self.display)
                return bool(
                    bounds
                    and _covers(_frame(self.hwnd)[1], bounds[0])
                    and _visible_at_center(self.hwnd, bounds[0])
                )
        except (gui.error, OSError):
            # A closed window or an inaccessible desktop is not proof of failure.
            return False

    def minimize(self):
        import win32con as con
        import win32gui as gui

        if self.covering() and gui.GetForegroundWindow() == self.hwnd:
            # Standard window manager request. Never send keystrokes to a game.
            ctypes.windll.user32.ShowWindowAsync(
                ctypes.c_void_p(self.hwnd), con.SW_MINIMIZE
            )
            for _ in range(12):
                if gui.GetForegroundWindow() != self.hwnd or gui.IsIconic(self.hwnd):
                    break
                time.sleep(0.015)

    def failure(self, lock, test):
        # Confirm persistent obstruction after the last asynchronous request.
        for _ in range(3):
            time.sleep(0.08)
            if not self.covering():
                return None
        if lock and test:
            return "전체화면이 남아 있습니다. 실제 경보에서는 PC 잠금을 요청합니다. 테스트에서는 잠그지 않습니다."
        if lock:
            if ctypes.windll.user32.LockWorkStation():
                return "전체화면이 남아 있어 Windows에 PC 잠금을 요청했습니다."
            return "전체화면이 남아 있고 PC 잠금 요청도 실패했습니다."
        return "전체화면이 남아 있습니다. 전체 화면 창 모드를 사용해 보세요."


def foreground_fullscreen(targets):
    import win32gui as gui
    import win32process

    try:
        hwnd = gui.GetForegroundWindow()
        if not hwnd or gui.GetClassName(hwnd) in {
            "Progman",
            "WorkerW",
            "Shell_TrayWnd",
            "Shell_SecondaryTrayWnd",
        }:
            return None
        _, pid = win32process.GetWindowThreadProcessId(hwnd)
        if pid == os.getpid() or any(
            key.startswith(f"win:{pid}:") and key.endswith(f":{hwnd}")
            for _, key, _ in targets
        ):
            return None
        selected = {display for display, _, _ in targets}
        with _physical_pixels():
            frame = _frame(hwnd)[1]
            for display, (rect, _) in _displays().items():
                if (not selected or display in selected) and _covers(frame, rect):
                    return Fullscreen(hwnd, pid, display)
    except (gui.error, OSError):
        pass
    return None


def _place(hwnd, pid, display, fullscreen):
    import win32con as con
    import win32gui as gui
    import win32process

    if win32process.GetWindowThreadProcessId(hwnd)[1] != pid:
        raise RuntimeError
    # A minimized window may restore to maximized, then need a second restore
    # before Windows will honor SetWindowPos.
    def maximized(handle):
        return gui.GetWindowPlacement(handle)[1] == con.SW_MAXIMIZE

    for pending in (gui.IsIconic, maximized):
        if pending(hwnd):
            ctypes.windll.user32.ShowWindowAsync(ctypes.c_void_p(hwnd), con.SW_RESTORE)
            for _ in range(30):
                if not pending(hwnd):
                    break
                time.sleep(0.01)
            else:
                raise RuntimeError("창 복원 실패")
    rect, work = display
    left, top, right, bottom = rect if fullscreen else work
    outer, visible = _frame(hwnd)
    for attempt in range(2 if fullscreen else 1):
        width, height = right - left, bottom - top
        if fullscreen:
            # The invisible resize border can change after a mixed-DPI move.
            x, y = left - (visible[0] - outer[0]), top - (visible[1] - outer[1])
            width += (visible[0] - outer[0]) + (outer[2] - visible[2])
            height += (visible[1] - outer[1]) + (outer[3] - visible[3])
        else:
            width = min(width, outer[2] - outer[0])
            height = min(height, outer[3] - outer[1])
            x = max(left, min(outer[0], right - width))
            y = max(top, min(outer[1], bottom - height))

        gui.SetWindowPos(
            hwnd,
            con.HWND_TOP,
            x,
            y,
            width,
            height,
            con.SWP_NOOWNERZORDER | con.SWP_ASYNCWINDOWPOS | con.SWP_SHOWWINDOW,
        )
        try:
            _activate(hwnd)
        except RuntimeError:
            # Foreground keyboard focus can be denied even when the selected
            # window is already visible above the other windows.
            if gui.IsIconic(hwnd) or not _visible_at_center(hwnd, _frame(hwnd)[1]):
                raise RuntimeError("지정 창을 앞으로 가져오지 못했습니다.") from None
        for _ in range(20):
            outer, visible = _frame(hwnd)
            if fullscreen:
                if _covers(visible, rect):
                    return None
            else:
                x1, y1, x2, y2 = visible
                if left <= (x1 + x2) // 2 < right and top <= (y1 + y2) // 2 < bottom:
                    return None
            time.sleep(0.01)
        if (
            fullscreen
            and attempt
            and _covers(visible, work)
            and _visible_at_center(hwnd, work)
        ):
            return "작업 표시줄을 제외한 영역에 배치했습니다."
    raise RuntimeError("지정한 화면 크기에 맞출 수 없습니다.")


def present(targets: list[tuple[str, str, bool]], *, warnings=None) -> list[str]:
    import win32gui as gui

    if (
        not 1 <= len(targets) <= 3
        or len({t[0] for t in targets}) != len(targets)
        or len({t[1] for t in targets}) != len(targets)
        or any(type(t[2]) is not bool for t in targets)
    ):
        return ["모니터마다 서로 다른 창을 선택하세요."]
    errors = []
    try:
        with _physical_pixels():
            displays = _displays()
            current = {key: (hwnd, pid) for key, _, pid, hwnd in _live()}
            # Raise the first requested display last so it retains keyboard focus.
            for index in reversed(range(len(targets))):
                display, window, full = targets[index]
                label = f"배치 {index + 1}"
                if display not in displays or window not in current:
                    errors.append(f"{label} · 모니터와 창을 다시 선택하세요.")
                    continue
                try:
                    note = _place(*current[window], displays[display], full)
                    if warnings is not None and note:
                        warnings.append(f"{label} · {note}")
                except RuntimeError as exc:
                    errors.append(
                        f"{label} · {str(exc) or '지정 창을 다시 확인하세요.'}"
                    )
                except (gui.error, OSError):
                    errors.append(f"{label} · Windows 창 전환 또는 크기 조절 실패")
    except (gui.error, OSError, RuntimeError):
        return ["Windows의 모니터와 창 목록을 확인하세요."]
    return errors
