"""One explicit operator choice. Presence samples never override a manual mode."""

import secrets
import time
from pathlib import Path

MODES = ("armed", "disarmed", "auto")
MATCH_SECONDS = 0.5
ABSENCE_SECONDS = 5.0
SAMPLE_TIMEOUT = 3.5


class Guard:
    def __init__(self, runtime: Path | None = None):
        self.path = runtime / "mode" if runtime else None
        mode = (
            self.path.read_text("utf-8").strip()
            if self.path and self.path.is_file()
            else "armed"
        )
        self.mode = mode if mode in MODES else "armed"
        # Never reconstruct biometric observations from disk. Start auto protected.
        self.armed = self.mode != "disarmed"
        self.event_id = None
        self.source = None
        self.last_report = None
        self.registered = False
        self.present = None
        self.since = 0.0

    def online(self, now):
        return self.last_report is not None and now - self.last_report <= SAMPLE_TIMEOUT

    def snapshot(self):
        online = self.online(time.monotonic())
        return {
            "mode": self.mode,
            "armed": self.armed,
            "mode_event_id": self.event_id,
            "mode_source": self.source,
            "front_online": online,
            "registered": self.registered,
            "presence": self.present if online else None,
        }

    def _set(self, armed, source):
        if self.armed != armed:
            self.armed = armed
            self.event_id = secrets.token_hex(12)
            self.source = source

    def select(self, mode):
        if mode not in MODES:
            raise ValueError("경계 모드를 확인하세요.")
        if mode == self.mode:
            return
        if self.path:
            self.path.parent.mkdir(mode=0o700, exist_ok=True)
            temp = self.path.with_suffix(".tmp")
            temp.write_text(mode, encoding="utf-8")
            temp.replace(self.path)
        self.mode = mode
        self.present = None
        if mode != "auto":
            self._set(mode == "armed", "manual")

    def report(self, registered: bool, present: bool | None):
        now = time.monotonic()
        if self.mode != "auto" or not registered:
            present = None
        if not self.online(now) or present is not self.present:
            self.since = now
        self.last_report = now
        self.registered = registered
        self.present = present
        # Unknown, stale or interrupted sampling cannot cause a disarm.
        if present is not None and now - self.since >= (
            MATCH_SECONDS if present else ABSENCE_SECONDS
        ):
            self._set(present, "auto")
