"""Select an existing window by executable path. Never inspect its title text."""

import ctypes
import ntpath
import os
import time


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


def _windows():
    import win32con as con
    import win32gui as gui
    import win32process

    windows = {}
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
                windows.setdefault(ntpath.normcase(path), (path, hwnd))
        except (gui.error, OSError):
            pass  # A window may close or belong to a process we cannot query.

    try:
        gui.EnumWindows(collect, None)
    except (gui.error, OSError):
        raise RuntimeError("실행 중인 앱 목록을 읽지 못했습니다.") from None
    return windows


def running_apps() -> list[tuple[str, str]]:
    return sorted(
        [
            (ntpath.splitext(ntpath.basename(path))[0], path)
            for path, _ in _windows().values()
        ],
        key=lambda pair: pair[0].casefold(),
    )


def focus_app(app_id: str) -> None:
    import win32con
    import win32gui as gui

    if not isinstance(app_id, str) or not ntpath.isabs(app_id):
        raise RuntimeError("전환할 앱을 다시 선택하세요.")
    target = _windows().get(ntpath.normcase(app_id))
    if target is None:
        raise RuntimeError("선택한 앱의 창을 이 데스크톱에서 열어 주세요.")
    _, hwnd = target
    try:
        restoring = gui.IsIconic(hwnd)
        if restoring:
            ctypes.windll.user32.ShowWindowAsync(
                ctypes.c_void_p(hwnd), win32con.SW_RESTORE
            )
        if gui.GetForegroundWindow() != hwnd:
            try:
                gui.SetForegroundWindow(hwnd)
            except (gui.error, OSError):
                if not restoring:
                    raise
        # Restoration and foreground activation can both complete asynchronously.
        for _ in range(20):
            if gui.GetForegroundWindow() == hwnd and not gui.IsIconic(hwnd):
                return
            time.sleep(0.015)
    except (gui.error, OSError):
        pass
    raise RuntimeError("Windows에서 선택한 창을 앞으로 가져오지 못했습니다.")
