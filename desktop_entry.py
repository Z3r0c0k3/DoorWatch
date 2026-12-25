"""GUI entry point for the desktop builds and their offline smoke test."""

import multiprocessing
import os
import sys
from pathlib import Path


def self_test():
    import tkinter
    from importlib.util import find_spec

    import certifi

    from doorwatch import app, replacement, updates  # noqa: F401
    from doorwatch.version import VERSION

    tkinter.Tcl().eval("info patchlevel")
    assert Path(certifi.where()).is_file()
    if getattr(sys, "frozen", False):
        for module in (
            "doorwatch.server",
            "doorwatch.vision",
            "doorwatch.config",
            "doorwatch.localserver",
            "cv2",
            "numpy",
        ):
            if find_spec(module) is not None:
                raise RuntimeError("Unexpected server dependency in agent: " + module)
    if sys.platform == "win32":
        import pythoncom  # noqa: F401
        import win32api  # noqa: F401
        import win32com.client  # noqa: F401
        import win32gui  # noqa: F401
        import win32process  # noqa: F401
        from windows_toasts import WindowsToaster  # noqa: F401
    if sys.platform in {"win32", "darwin"}:
        from doorwatch.desktop import running_apps

        assert isinstance(running_apps(), list)
    updates.credential_store()
    if sys.stdout:
        print(f"DoorWatch {VERSION} OK")


if __name__ == "__main__":
    multiprocessing.freeze_support()
    if "--self-test" in sys.argv:
        try:
            self_test()
        except Exception:
            if sys.stderr:
                raise
            raise SystemExit(1) from None
    else:
        from doorwatch import app
        from doorwatch.paths import data_dir

        if getattr(sys, "frozen", False):
            os.chdir(data_dir())
        app.main()
