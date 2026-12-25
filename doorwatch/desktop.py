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


def _show(screen, space, targets, fallback, lock_if_blocked=False, test=False):
    windows = sys.platform == "win32"
    apps = _platform_apps()
    blocker = None
    if windows:
        blocker = apps.foreground_fullscreen(targets if screen == "windows" else ())
        if blocker:
            blocker.minimize()

    warnings = []

    def place():
        warnings.clear()
        try:
            if windows:
                return apps.present(list(targets), warnings=warnings)
            return apps.present(list(targets))
        except Exception as exc:  # noqa: BLE001 - still apply the chosen fallback
            logger.warning("App activation failed (%s)", type(exc).__name__)
            return ["창 배치에 실패했습니다. 실행 상태와 권한을 확인하세요."]

    issues = place() if screen == "windows" else []
    if blocker and blocker.covering():
        # Exclusive fullscreen can take a moment to release the display.
        blocker.minimize()
        if screen == "windows":
            issues = place()
            if not issues and blocker.covering():
                issues = ["전체화면 창에 가려졌습니다."]
    if screen == "switch" or (issues and fallback):
        try:
            _switch(space)
        except Exception:  # Still check the actual obstruction below.
            if not blocker:
                raise
            issues.append("전체 최소화 요청 실패")
        else:
            if screen == "windows":
                if windows:
                    # MinimizeAll also hides any successful placements. Restore
                    # the selected targets even when another target is stale.
                    issues = place()
                    if issues:
                        issues.append("전체 최소화 후 재배치 실패")
                else:
                    issues.append("대체 데스크탑 이동을 요청했습니다.")

    if blocker:
        failure = blocker.failure(lock_if_blocked, test)
        if failure:
            issues.insert(0, failure)
    return " · ".join(issues + warnings) or None


def react(
    event: str,
    space: int = 1,
    *,
    owner_name: str | None = None,
    screen: str = "switch",
    targets: tuple[tuple[str, str, bool], ...] = (),
    fallback: bool = False,
    lock_if_blocked: bool = False,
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
            actions["화면 전환"] = pool.submit(
                _show, screen, space, targets, fallback, lock_if_blocked is True, test
            )
        if notify:
            actions["시스템 알림"] = pool.submit(_notify, message)
        # Both jobs are already running. Finish the initial toast first so
        # that a warning can't be overwritten by the original alert.
        for name, action in reversed(actions.items()):
            try:
                warning = action.result()
                if warning:
                    errors.append(warning)
                    if notify and name == "화면 전환" and sys.platform == "win32":
                        try:
                            _notify(
                                ("[동작 테스트] " if test else "[DoorWatch] ") + warning
                            )
                        except Exception as exc:  # noqa: BLE001
                            logger.warning(
                                "Protocol warning toast failed (%s)", type(exc).__name__
                            )
            except Exception as exc:  # noqa: BLE001 - isolate COM, toast and AppleScript errors
                logger.error("%s failed (%s)", name, type(exc).__name__)
                errors.append(f"{name} 실패")
    return tuple(errors)
