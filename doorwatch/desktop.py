"""Local reactions for the logged-in Windows or macOS user."""

import logging
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor

logger = logging.getLogger(__name__)
_MESSAGES = {
    "person": "[Code Red] 문 앞에 사람이 감지되었습니다.",
    "door": "[Code Yellow] 문이 움직였습니다.",
    "gap": "[Code Red] 문틈에 변화가 감지되었습니다.",
    "offline": "[Code Black] 서버와 카메라 연결을 확인해 주세요.",
    "armed": "[경계 활성화] {name}님 환영합니다.",
    "disarmed": "[경계 해제] 자리를 비워 경계가 해제되었습니다.",
}


def _osascript(script: str, *arguments: str) -> None:
    subprocess.run(
        ["/usr/bin/osascript", "-e", script, *arguments],
        check=True,
        timeout=5,
        capture_output=True,
        encoding="utf-8",
        errors="replace",
    )


def _switch(space: int) -> None:
    if sys.platform == "win32":
        import pythoncom
        from win32com.client import Dispatch

        # COM initialization is per thread. MinimizeAll never toggles windows back.
        pythoncom.CoInitialize()
        try:
            Dispatch("Shell.Application").MinimizeAll()
        finally:
            pythoncom.CoUninitialize()
    else:
        if type(space) is not int or not 1 <= space <= 9:
            raise ValueError("macOS desktop must be an integer from 1 to 9")
        _osascript(
            f'tell application "System Events" to keystroke "{space}" using control down'
        )


def _notify(message: str) -> None:
    if sys.platform == "win32":
        from windows_toasts import Toast, WindowsToaster

        toast = Toast()
        toast.text_fields = [message]
        WindowsToaster("Doorwatch").show_toast(toast)
    else:
        # Keep server-provided display names out of AppleScript source code.
        _osascript(
            'on run argv\n display notification (item 1 of argv) with title "Doorwatch"\nend run',
            message,
        )


def _platform_apps():
    if sys.platform == "win32":
        from . import focus_windows as apps
    elif sys.platform == "darwin":
        from . import focus_macos as apps
    else:
        raise RuntimeError("이 운영체제에서는 실행 중인 앱을 가져올 수 없습니다.")
    return apps


def window_catalog():
    apps = _platform_apps()
    return apps.monitors(), apps.windows()


def _show(screen, space, targets, fallback):
    if screen == "switch":
        _switch(space)
        return None
    try:
        issues = _platform_apps().present(list(targets))
    except Exception as exc:  # noqa: BLE001 - a native failure still needs the configured fallback
        logger.warning("App activation failed (%s)", type(exc).__name__)
        issues = ["창 배치에 실패했습니다. 실행 상태와 권한을 확인하세요."]
    if not issues:
        return None
    if fallback:
        _switch(space)
        return "창 배치 실패로 대체 동작을 요청했습니다. 창을 다시 지정하세요."
    return " · ".join(issues)


def react(
    event: str,
    space: int = 1,
    *,
    owner_name: str | None = None,
    screen: str = "switch",
    targets: tuple[tuple[str, str, bool], ...] = (),
    fallback: bool = False,
    notify: bool = True,
    test: bool = False,
) -> tuple[str, ...]:
    """Run selected actions independently. Return display-safe errors to the UI."""
    if event not in _MESSAGES:
        logger.warning("Ignoring unknown desktop event")
        return ("알 수 없는 감지 유형입니다.",)
    switch = screen in ("switch", "windows") and event in ("person", "gap")
    if not switch and not notify:
        return ()
    if sys.platform not in {"win32", "darwin"}:
        logger.error("Unsupported desktop platform: %s", sys.platform)
        return ("Windows와 macOS에서만 지원합니다.",)

    if (
        not isinstance(owner_name, str)
        or not owner_name.strip()
        or not owner_name.isprintable()
    ):
        owner_name = "사용자"
    message = _MESSAGES[event].format(name=owner_name.strip()[:64])
    if test:
        message = "[동작 테스트] " + message
    errors = []
    with ThreadPoolExecutor(max_workers=2) as pool:
        actions = {}
        if switch:
            actions["화면 전환"] = pool.submit(_show, screen, space, targets, fallback)
        if notify:
            actions["시스템 알림"] = pool.submit(_notify, message)
        for name, action in actions.items():
            try:
                warning = action.result()
                if warning:
                    errors.append(warning)
            except Exception as exc:  # noqa: BLE001 - isolate COM, toast and AppleScript errors
                logger.error("%s failed (%s)", name, type(exc).__name__)
                errors.append(f"{name} 실패")
    return tuple(errors)
