"""Local reactions for the logged-in Windows or macOS user."""

import logging
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor

logger = logging.getLogger(__name__)
_MESSAGES = {
    "person": "문 앞에 사람이 감지되었습니다.",
    "door": "문이 움직였습니다.",
    "gap": "문틈에 변화가 감지되었습니다.",
    "offline": "감지 연결을 확인해 주세요.",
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


def react(event: str, space: int = 1, *, owner_name: str | None = None) -> None:
    """Attempt both actions independently and never restore the previous screen."""
    if event not in _MESSAGES:
        logger.warning("Ignoring unknown desktop event")
        return
    if sys.platform not in {"win32", "darwin"}:
        logger.error("Unsupported desktop platform: %s", sys.platform)
        return

    if (
        not isinstance(owner_name, str)
        or not owner_name.strip()
        or not owner_name.isprintable()
    ):
        owner_name = "사용자"
    message = _MESSAGES[event].format(name=owner_name.strip()[:64])
    with ThreadPoolExecutor(max_workers=2) as pool:
        actions = {}
        if event in ("person", "door", "gap"):
            actions["desktop switch"] = pool.submit(_switch, space)
        actions["notification"] = pool.submit(_notify, message)
        for name, action in actions.items():
            try:
                action.result()
            except subprocess.CalledProcessError as exc:
                logger.error("%s failed (exit %s)", name, exc.returncode)
            except Exception:
                logger.exception("%s failed", name)
