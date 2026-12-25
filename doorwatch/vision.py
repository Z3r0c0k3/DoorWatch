"""Local doorway motion detection and asynchronous person inference."""

import hashlib
import math
import os
import threading
import time
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from functools import cache
from pathlib import Path
from tempfile import NamedTemporaryFile
from urllib.request import urlopen

import cv2
import numpy as np

from .config import MODEL, ServerConfig
from .layout import SIZE
from .motion import GapMotion

# Apache-2.0, https://huggingface.co/opencv/object_detection_nanodet
# Pin both the OpenCV Zoo revision and its Git LFS object ID.
_URL = (
    "https://media.githubusercontent.com/media/opencv/opencv_zoo/"
    "48b10fa505aeb51fbd127fc60a5c660040e823b7/models/object_detection_nanodet/"
    "object_detection_nanodet_2022nov.onnx"
)
_SHA256 = "4b82da9944b88577175ee23a459dce2e26e6e4be573def65b1055dc2d9720186"
_SIZE = 3_800_954
_SIDE = 416
_MEAN = np.array((103.53, 116.28, 123.675), dtype=np.float32)
_STD = np.array((57.375, 57.12, 58.395), dtype=np.float32)


def _verify(data: bytes) -> bytes:
    if len(data) != _SIZE or hashlib.sha256(data).hexdigest() != _SHA256:
        raise ValueError("NanoDet 모델의 SHA-256 확인에 실패했습니다.")
    return data


def download_model(path: Path) -> None:
    """Install the pinned model atomically. Leave unrelated files untouched."""
    if path.exists():
        _verify(path.read_bytes())
        return
    with urlopen(_URL, timeout=30) as response:
        data = _verify(response.read(_SIZE + 1))
    path.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=path.parent, delete_on_close=False) as tmp:
        tmp.write(data)
        tmp.close()
        Path(tmp.name).replace(path)


def _blob(frame: np.ndarray, roi: tuple[float, float, float, float]) -> np.ndarray:
    """Crop first, then letterbox the doorway to the model's square RGB input."""
    h, w = frame.shape[:2]
    x1, y1, x2, y2 = roi
    crop = frame[int(y1 * h) : math.ceil(y2 * h), int(x1 * w) : math.ceil(x2 * w)]
    h, w = crop.shape[:2]
    scale = _SIDE / max(w, h)
    width, height = max(1, round(w * scale)), max(1, round(h * scale))
    x, y = (_SIDE - width) // 2, (_SIDE - height) // 2
    rgb = np.zeros((_SIDE, _SIDE, 3), dtype=np.float32)
    resized = cv2.resize(crop, (width, height), interpolation=cv2.INTER_AREA)
    rgb[y : y + height, x : x + width] = resized[:, :, ::-1]
    return cv2.dnn.blobFromImage((rgb - _MEAN) / _STD)


def _person_score(net, frame, roi) -> float:
    net.setInput(_blob(frame, roi))
    outputs = net.forward(net.getUnconnectedOutLayersNames())
    # The entire input is the selected region. Only presence is needed, so
    # skip the box regression heads (32 columns) and duplicate suppression.
    heads = [head for head in outputs if head.shape[-1] == 80]
    if not heads:
        raise ValueError("NanoDet의 COCO 분류 출력을 찾을 수 없습니다.")
    return max(
        float(head[..., 0].max(where=head.argmax(axis=-1) == 0, initial=0))
        for head in heads
    )


def _load_net(model: Path):
    weights = np.frombuffer(_verify(model.read_bytes()), dtype=np.uint8)
    net = cv2.dnn.readNetFromONNX(weights)
    if os.getenv("DOORWATCH_CONTAINER") == "1":
        net.setPreferableBackend(cv2.dnn.DNN_BACKEND_OPENCV)
        net.setPreferableTarget(cv2.dnn.DNN_TARGET_CPU)
    return net


def check_frames(config: ServerConfig, images: list[Path]) -> None:
    """Analyze a sequence locally without broadcasting events."""
    from .region import _first_frame, read_still

    net = _load_net(MODEL)
    motion = (
        GapMotion(config.motion_pixels, config.gap_area)
        if config.layout == "door_gap"
        else None
    )
    for i, path in enumerate(images or [None], start=1):
        frame = read_still(path) if path else _first_frame(config.source)
        # Viewer borders can leave captures a couple of pixels apart in height.
        # Normalize stills only. Stream resolution changes must reset tracking.
        if motion and path:
            frame = cv2.resize(frame, SIZE)
        reason = motion.update(frame) if motion else None
        score = _person_score(net, frame, config.roi)
        fields = [f"{i}번", f"사람 {score:.3f}/{config.threshold:.2f}"]
        if motion:
            gap = f"{motion.gap_px}px" if motion.gap_px is not None else "측정 불가"
            fields += [
                f"문 이동 {motion.displacement:g}px",
                f"문틈 높이 {gap}",
                f"문틈 변화 {motion.area}px²",
            ]
        if reason:
            fields.append("문 움직임" if reason == "door" else "문틈 변화")
        elif score >= config.threshold:
            fields.append("사람 감지 후보")
        else:
            fields.append("기준 장면" if i == 1 and motion else "미감지")
        print(" · ".join(fields))
    print("로컬 검사만 수행했습니다. 알림과 화면 전환은 실행하지 않습니다.")


@cache
def _configure_capture() -> None:
    # Native error messages can include the input URL. Configure before the
    # first VideoCapture opens, which is when FFmpeg initializes its logger.
    getattr(cv2.utils, "logging", cv2).setLogLevel(0)
    options = {
        "OPENCV_FFMPEG_LOGLEVEL": "-8",
        # Avoid waiting for a long FPS estimate on startup or reconnection.
        "OPENCV_FFMPEG_CAPTURE_OPTIONS": "rtsp_transport;tcp|fpsprobesize;1",
    }
    os.environ.update(options)
    if os.name == "nt":
        # OpenCV's Windows FFmpeg plugin uses the legacy CRT, which keeps
        # its own environment separate from Python's universal CRT.
        import ctypes

        putenv = ctypes.CDLL("msvcrt")._putenv
        putenv.argtypes = [ctypes.c_char_p]
        putenv.restype = ctypes.c_int
        for key, value in options.items():
            if putenv(f"{key}={value}".encode("ascii")):
                raise RuntimeError("FFmpeg 스트림 설정에 실패했습니다.")


def _frames(source: str, stop: threading.Event):
    """Drain the live decoder continuously. Pace local test clips in real time."""
    _configure_capture()
    live = source.lower().startswith(("rtsp://", "rtsps://"))
    params = [
        cv2.CAP_PROP_OPEN_TIMEOUT_MSEC,
        5000,
        cv2.CAP_PROP_READ_TIMEOUT_MSEC,
        2500,
        cv2.CAP_PROP_N_THREADS,
        1,  # Avoid buffering one frame per decoder thread.
    ]
    capture = cv2.VideoCapture()
    try:
        if not capture.open(source, cv2.CAP_FFMPEG, params):
            return
        if not live:
            rate = capture.get(cv2.CAP_PROP_FPS)
            period = 1 / rate if math.isfinite(rate) and rate > 0 else 1 / 25
            due = time.monotonic()
        while not stop.is_set():
            if not live:
                if stop.wait(due - time.monotonic()):
                    return
                due += period
            ok, frame = capture.read()
            if not ok or frame is None:
                return
            yield frame
    except cv2.error:
        # A failed read/open is a loss of monitoring, never a clear doorway.
        return
    finally:
        capture.release()


def _preview_jpeg(frame, motion: GapMotion | None) -> bytes:
    """Draw only on a scaled copy, never on the detector's reference frame."""
    height, width = frame.shape[:2]
    scale = min(640 / width, 480 / height, 1)
    size = max(1, round(width * scale)), max(1, round(height * scale))
    image = cv2.resize(frame, size, interpolation=cv2.INTER_AREA)
    if motion is not None and motion.door_polygon:
        panel = np.rint(np.asarray(motion.door_polygon) * size).astype(np.int32)
        tint = image.copy()
        cv2.fillPoly(tint, [panel], (166, 226, 61))
        cv2.addWeighted(tint, 0.09, image, 0.91, 0, dst=image)
        cv2.polylines(image, [panel], True, (166, 226, 61), 1, cv2.LINE_AA)
        for line in (*motion.guides, motion.gap_polygon):
            if not line:
                continue
            points = np.rint(np.asarray(line) * size).astype(np.int32)
            closed = line is motion.gap_polygon
            color = (255, 224, 83) if closed else (99, 209, 255)
            cv2.polylines(image, [points], closed, (55, 44, 25), 3, cv2.LINE_AA)
            cv2.polylines(
                image, [points], closed, color, 1 if closed else 2, cv2.LINE_AA
            )
    ok, jpg = cv2.imencode(".jpg", image, [cv2.IMWRITE_JPEG_QUALITY, 78])
    return jpg.tobytes() if ok else b""


def monitor(
    source: str,
    model: Path,
    roi: tuple[float, float, float, float],
    threshold: float,
    fps: float,
    emit: Callable[[bool | str | None], None],
    stop: threading.Event,
    *,
    motion_pixels: float | None = None,
    gap_area: int = 50,
    preview: Callable[[bytes], None] | None = None,
    gap_info: Callable[[int | None], None] | None = None,
) -> None:
    """Report sampled frames until stopped. Signal loss and retry on EOF."""
    x1, y1, x2, y2 = roi
    if not (0 <= x1 < x2 <= 1 and 0 <= y1 < y2 <= 1):
        raise ValueError("ROI 범위는 0 ≤ x1 < x2 ≤ 1, 0 ≤ y1 < y2 ≤ 1입니다.")
    if not (0 < threshold <= 1 and math.isfinite(fps) and fps > 0):
        raise ValueError("탐지 임계값과 FPS를 확인하세요.")
    net = _load_net(model)

    def analyze(frame):
        result = _person_score(net, frame, roi) >= threshold
        if not stop.is_set():
            emit(result)

    # Run the cheap motion check before the neural network throttle, even
    # while the previous person inference is busy. Reset on every reconnect.
    with ThreadPoolExecutor(max_workers=1, thread_name_prefix="nanodet") as worker:
        while not stop.is_set():
            motion = (
                GapMotion(motion_pixels, gap_area)
                if motion_pixels is not None
                else None
            )
            pending = None
            due = time.monotonic()
            preview_due = due
            for frame in _frames(source, stop):
                if motion is not None:
                    reason = motion.update(frame)
                    if reason is not None and not stop.is_set():
                        emit(reason)
                now = time.monotonic()
                if preview and now >= preview_due and not stop.is_set():
                    if motion is not None and gap_info:
                        gap_info(motion.gap_px)
                    preview(_preview_jpeg(frame, motion))
                    preview_due = now + 0.25
                if now < due or (pending is not None and not pending.done()):
                    continue
                if pending is not None:
                    pending.result()
                pending = worker.submit(analyze, frame)
                due = max(due + 1 / fps, now)
            if pending is not None:
                pending.result()  # No old result may follow the disconnect.
            if not stop.is_set():
                emit(None)
                stop.wait(1.0)
