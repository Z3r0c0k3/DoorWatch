"""GUI entry point for the desktop builds and their offline smoke test."""

import multiprocessing
import os
import sys
from pathlib import Path


def self_test():
    import tkinter

    import certifi
    import cv2

    from doorwatch import app, localserver, replacement, updates  # noqa: F401
    from doorwatch.config import MODEL
    from doorwatch.version import VERSION
    from doorwatch.vision import _verify

    tkinter.Tcl().eval("info patchlevel")
    assert Path(certifi.where()).is_file()
    assert Path(app.__file__).with_name("hub.html").is_file()
    _verify(MODEL.read_bytes())
    if not cv2.videoio_registry.hasBackend(cv2.CAP_FFMPEG):
        raise RuntimeError("The RTSP backend is missing from this package.")
    assert not cv2.dnn.readNetFromONNX(str(MODEL)).empty()
    if sys.platform == "win32":
        import pythoncom  # noqa: F401
        import win32com.client  # noqa: F401
        from windows_toasts import WindowsToaster  # noqa: F401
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
