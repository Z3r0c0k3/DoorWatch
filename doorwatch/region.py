"""Choose the person rectangle on a local frame. Never save the image."""

import os
import re
import stat
import threading
import tomllib
from contextlib import closing
from pathlib import Path
from tempfile import NamedTemporaryFile

from .config import ServerConfig

_PERSON_COLOR = "#36ee74"
_GAP_COLOR = "#52d2ff"
_EDGE_COLOR = "#ffd163"
_PANEL_COLOR = "#3de2a6"


def _rectangle(start, end, width, height):
    """Convert a drag in either direction to normalized image coordinates."""
    x1, x2 = sorted(max(0, min(width, x)) for x in (start[0], end[0]))
    y1, y2 = sorted(max(0, min(height, y)) for y in (start[1], end[1]))
    if x1 == x2 or y1 == y2:
        return None
    return tuple(
        round(n, 5) for n in (x1 / width, y1 / height, x2 / width, y2 / height)
    )


def _save(path: Path, original: bytes, roi) -> None:
    left, top, right, bottom = roi
    if not (0 <= left < right <= 1 and 0 <= top < bottom <= 1):
        raise ValueError("선택 영역이 이미지 범위를 벗어났습니다.")
    # Keep whitespace, comments, BOM and line endings byte-for-byte.
    matches = list(
        re.finditer(
            rb"(?m)^(?:\xef\xbb\xbf)?[ \t]*roi[ \t]*=[ \t]*(\[[^\]\r\n]*\])[ \t]*(?:#[^\r\n]*)?\r?$",
            original,
        )
    )
    if len(matches) != 1:
        raise ValueError("한 줄로 된 roi 설정을 찾지 못했습니다.")
    start, end = matches[0].span(1)
    updated = original[:start] + str(list(roi)).encode("ascii") + original[end:]
    expected = tomllib.loads(original.decode("utf-8-sig"))
    expected["roi"] = list(roi)
    if tomllib.loads(updated.decode("utf-8-sig")) != expected:
        raise ValueError("roi만 변경할 수 없습니다.")

    with NamedTemporaryFile(dir=path.parent, delete_on_close=False) as temp:
        temp.write(updated)
        temp.flush()
        os.fsync(temp.fileno())
        temp.close()
        replacement = Path(temp.name)
        if path.is_symlink() or path.read_bytes() != original:
            raise ValueError("설정이 변경되었거나 링크입니다. 저장을 중단했습니다.")
        if os.name == "nt":
            import ctypes

            # Preserve the existing Windows ACL on the file containing credentials.
            if not ctypes.windll.kernel32.ReplaceFileW(
                str(path), str(replacement), None, 0, None, None
            ):
                raise ctypes.WinError()
        else:
            replacement.chmod(stat.S_IMODE(path.stat().st_mode))
            replacement.replace(path)


def _first_frame(source: str):
    from .vision import _frames

    with closing(_frames(source, threading.Event())) as frames:
        frame = next(frames, None)
    if frame is None:
        raise ValueError("첫 화면을 읽지 못했습니다. 카메라 주소와 연결을 확인하세요.")
    return frame


def read_still(path: Path):
    """For local checks only, omit narrow, solid viewer borders on 16:9 captures."""
    import cv2
    import numpy as np

    encoded = np.frombuffer(path.read_bytes(), dtype=np.uint8)
    frame = cv2.imdecode(encoded, cv2.IMREAD_COLOR) if encoded.size else None
    if frame is None:
        raise ValueError("사진을 읽을 수 없습니다.")
    h, w = frame.shape[:2]
    if 1.79 < w / h < 1.95:
        # The viewer adds black bars to both sides and sometimes a thin
        # white window border. Ignore those when the result matches 16:9.
        columns = np.flatnonzero(frame[h // 3 :, :, :].max(axis=(0, 2)) > 3)
        columns = columns[(columns > 1) & (columns < w - 2)]
        if columns.size:
            left, right = int(columns[0]), int(columns[-1]) + 1
            top = 0
            while top < h * 0.015 and frame[top, left:right].min() > 235:
                top += 1
            if (
                min(left, w - right) > 0.008 * w
                and abs(left - (w - right)) < 0.01 * w
                and abs((right - left) / (h - top) - 16 / 9) < 0.012
            ):
                return frame[top:, left:right]
    return frame


def _draw_regions(canvas, width, height, motion):
    """Only the person rectangle is draggable. Measure the gap from this frame."""
    box = canvas.create_rectangle(0, 0, 0, 0, outline=_PERSON_COLOR, width=3)
    if motion is not None:
        if motion.door_polygon:
            canvas.create_polygon(
                [(x * width, y * height) for x, y in motion.door_polygon],
                fill="",
                outline=_PANEL_COLOR,
                width=2,
            )
        for line in motion.guides:
            canvas.create_line(
                [(x * width, y * height) for x, y in line], fill=_EDGE_COLOR, width=3
            )
        if motion.gap_polygon:
            points = [(x * width, y * height) for x, y in motion.gap_polygon]
            canvas.create_polygon(
                points, fill="", outline=_GAP_COLOR, width=3, dash=(9, 4)
            )
    return box


def _choose(frame, initial, layout):
    import cv2

    try:
        import tkinter as tk
        from tkinter import ttk
    except ImportError:
        raise ValueError("영역 선택에는 Tk가 설치된 Python이 필요합니다.") from None

    try:
        root = tk.Tk()
    except tk.TclError:
        raise ValueError("화면이 연결된 서버의 로컬 데스크탑에서 실행하세요.") from None
    root.title("Doorwatch · 감지 영역")
    root.resizable(False, False)
    h, w = frame.shape[:2]
    scale = min(
        1,
        1200 / w,
        root.winfo_screenwidth() * 0.9 / w,
        root.winfo_screenheight() * 0.7 / h,
    )
    width, height = max(1, round(w * scale)), max(1, round(h * scale))
    thumbnail = cv2.resize(frame, (width, height), interpolation=cv2.INTER_AREA)
    ok, png = cv2.imencode(".png", thumbnail)
    if not ok:
        root.destroy()
        raise ValueError("화면을 표시할 수 없습니다.")
    image = tk.PhotoImage(master=root, data=png.tobytes(), format="png")
    motion = None
    if layout == "door_gap":
        from .motion import GapMotion

        motion = GapMotion()
        motion.update(frame)
        legend = tk.Frame(root, bg="#132131", pady=8)
        legend.pack(fill="x")
        for color, label in (
            (_PERSON_COLOR, "실선  사람 · 드래그로 조정"),
            (_PANEL_COLOR, "문짝 외곽선"),
            (_EDGE_COLOR, "움직임 기준선"),
            (_GAP_COLOR, "점선  아래쪽 문틈의 물체"),
        ):
            tk.Label(legend, text=label, bg="#132131", fg=color, padx=12).pack(
                side="left"
            )
        hint = (
            f"문틈 자동 조정 · {motion.gap_px}px · 하늘색 영역이 아래쪽 틈 안에 있는지 확인하세요."
            if motion.gap_px is not None
            else "문틈 측정 불가 · 문짝과 아래 받침이 모두 보이는지 확인하세요."
        )
    else:
        hint = "문 앞을 드래그하세요. 책상은 제외하고 상체가 보일 곳까지 포함하세요."
    ttk.Label(root, text=hint).pack(pady=10)
    canvas = tk.Canvas(
        root, width=width, height=height, highlightthickness=0, cursor="crosshair"
    )
    canvas.pack()
    canvas.create_image(0, 0, anchor="nw", image=image)
    box = _draw_regions(canvas, width, height, motion)
    coordinates = tk.StringVar(master=root)
    roi, anchor, result = initial, None, None

    def draw():
        x1, y1, x2, y2 = roi
        canvas.coords(box, x1 * width, y1 * height, x2 * width, y2 * height)
        coordinates.set(f"roi = {list(roi)}")

    def begin(event):
        nonlocal anchor
        anchor = event.x, event.y

    def drag(event):
        nonlocal roi
        if anchor is not None:
            roi = _rectangle(anchor, (event.x, event.y), width, height) or roi
            draw()

    def save():
        nonlocal result
        result = roi
        root.destroy()

    draw()
    canvas.bind("<ButtonPress-1>", begin)
    canvas.bind("<B1-Motion>", drag)
    canvas.bind("<ButtonRelease-1>", drag)
    bar = ttk.Frame(root, padding=10)
    bar.pack(fill="x")
    ttk.Button(bar, text="저장", command=save).pack(side="right")
    ttk.Button(bar, text="취소", command=root.destroy).pack(side="right", padx=8)
    ttk.Entry(bar, textvariable=coordinates, state="readonly", width=48).pack(
        side="left", expand=True, fill="x"
    )
    root.bind("<Escape>", lambda event: root.destroy())
    root.mainloop()
    return result


def select_region(config: ServerConfig, image: Path | None = None) -> None:
    path = Path("server.toml")
    original = path.read_bytes()
    if ServerConfig.settings(path) != config:
        raise ValueError("설정이 변경되었습니다. 다시 실행하세요.")
    frame = read_still(image) if image else _first_frame(config.source)
    roi = _choose(frame, config.roi, config.layout)
    if roi is None:
        return
    try:
        _save(path, original, roi)
    except (OSError, ValueError) as exc:
        reason = (
            str(exc) if isinstance(exc, ValueError) else "설정 파일을 쓸 수 없습니다."
        )
        raise ValueError(
            f"{reason}\nserver.toml에 직접 입력하세요.\nroi = {list(roi)}"
        ) from None
    print(f"server.toml에 저장했습니다.\nroi = {list(roi)}")
