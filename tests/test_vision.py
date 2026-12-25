import hashlib
import io
import threading
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import Mock, patch

try:
    from doorwatch import region, vision
    from doorwatch.vision import cv2, np
except ModuleNotFoundError as exc:
    if exc.name not in ("cv2", "numpy"):
        raise
    raise unittest.SkipTest("Run with --extra vision") from exc


FULL = (0.0, 0.0, 1.0, 1.0)
MODEL = Path(__file__).resolve().parents[1] / "models" / "person.onnx"


class StillImageTests(unittest.TestCase):
    def test_preview_omits_viewer_borders_but_preserves_native_frames(self):
        view = np.full((686, 1223, 3), 110, np.uint8)
        night = np.pad(view, ((4, 0), (29, 28), (0, 0)))
        night[:3] = 255
        night[3] = 242
        night[:, 0] = 255
        day = np.pad(view, ((0, 0), (27, 28), (0, 0)))
        raw = np.zeros((720, 1280, 3), np.uint8)
        path = Mock()
        path.read_bytes.return_value = b"image"
        with patch.object(vision.cv2, "imdecode", side_effect=[day, night, raw]):
            for expected in (view, view, raw):
                np.testing.assert_array_equal(region.read_still(path), expected)


class ModelTests(unittest.TestCase):
    def test_verified_download_is_idempotent(self):
        data = b"test model"
        with (
            TemporaryDirectory() as folder,
            patch.object(vision, "_SIZE", len(data)),
            patch.object(vision, "_SHA256", hashlib.sha256(data).hexdigest()),
            patch.object(vision, "urlopen", return_value=io.BytesIO(data)) as fetch,
        ):
            target = Path(folder) / "models" / "person.onnx"
            vision.download_model(target)
            vision.download_model(target)
            self.assertEqual(target.read_bytes(), data)
            fetch.assert_called_once()

    def test_unverified_data_is_never_installed(self):
        with (
            TemporaryDirectory() as folder,
            patch.object(vision, "urlopen", return_value=io.BytesIO(b"broken")),
        ):
            target = Path(folder) / "person.onnx"
            with self.assertRaises(ValueError):
                vision.download_model(target)
            self.assertFalse(target.exists())
            target.write_bytes(b"original")
            with self.assertRaises(ValueError):
                vision.download_model(target)
            self.assertEqual(target.read_bytes(), b"original")

    def test_crop_excludes_room_and_preserves_aspect_ratio(self):
        frame = np.zeros((40, 40, 3), dtype=np.uint8)
        frame[:, :20] = (255, 0, 0)
        frame[:, 20:] = (0, 0, 255)
        blob = vision._blob(frame, (0.5, 0, 1, 1))
        self.assertEqual(blob.shape, (1, 3, 416, 416))
        self.assertGreater(blob[0, 0, 208, 208], 0)  # Red in the center
        self.assertLess(blob[0, 0, 208, 5], 0)  # Padding at the sides
        self.assertLess(blob[0, 2].max(), 0)  # No blue from outside the crop

    def test_only_the_top_coco_person_class_counts(self):
        net = Mock()
        frame = np.zeros((24, 32, 3), dtype=np.uint8)
        scores = np.zeros((1, 2, 80), dtype=np.float32)
        net.forward.return_value = [np.ones((1, 2, 32)), scores]
        scores[0, 0, :2] = (0.5, 0.9)
        scores[0, 1, 0] = 0.2
        self.assertLess(vision._person_score(net, frame, FULL), 0.35)
        scores[0, 1, 0] = 0.7
        self.assertGreater(vision._person_score(net, frame, FULL), 0.35)


class CaptureTests(unittest.TestCase):
    def test_preview_guide_is_drawn_only_on_small_jpeg(self):
        from tests.test_motion import current_view

        motion = vision.GapMotion()
        motion.update(current_view())
        original = np.zeros((720, 1280, 3), dtype=np.uint8)
        for guide in (motion, None):
            data = vision._preview_jpeg(original, guide)
            decoded = cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR)
            self.assertEqual(decoded.shape, (360, 640, 3))
            self.assertEqual(bool(decoded.any()), guide is not None)
            self.assertFalse(original.any())

    def test_preview_and_gap_callback_use_the_live_measurement(self):
        from tests.test_motion import current_view

        heights, images = [], []
        frame = current_view(dy=-36)
        expected = vision.GapMotion()
        expected.update(frame)
        stop = threading.Event()
        with (
            patch.object(vision, "_frames", return_value=iter([frame])),
            patch.object(vision, "_load_net"),
            patch.object(vision, "_person_score", return_value=0.0),
        ):
            vision.monitor(
                "source",
                MODEL,
                FULL,
                0.35,
                10,
                lambda value: stop.set() if value is None else None,
                stop,
                motion_pixels=2,
                preview=images.append,
                gap_info=heights.append,
            )
        self.assertEqual(heights, [expected.gap_px])
        self.assertIsInstance(heights[0], int)
        self.assertEqual(images, [vision._preview_jpeg(frame, expected)])

    def test_small_motion_bypasses_inference_and_fps_limit(self):
        from tests.test_motion import doorway

        started, release, stop = threading.Event(), threading.Event(), threading.Event()
        reports = []

        def fake_stream():
            yield doorway()
            self.assertTrue(started.wait(3))
            try:
                yield doorway(dx=2)
                self.assertEqual(reports, ["door"])
            finally:
                release.set()

        def slow_detect(*args):
            started.set()
            self.assertTrue(release.wait(3))
            return 0.0

        def emit(value):
            reports.append(value)
            if value is None:
                stop.set()

        with (
            patch.object(vision, "_frames", return_value=fake_stream()),
            patch.object(vision, "_load_net"),
            patch.object(vision, "_person_score", side_effect=slow_detect),
        ):
            vision.monitor(
                "source", MODEL, FULL, 0.35, 1, emit, stop, motion_pixels=2.0
            )
        self.assertEqual(reports, ["door", False, None])

    def test_reconnection_does_not_use_a_stale_door_reference(self):
        from tests.test_motion import doorway

        reports = []
        stop = threading.Event()

        def emit(value):
            reports.append(value)
            if reports.count(None) == 2:
                stop.set()

        with (
            patch.object(
                vision,
                "_frames",
                side_effect=[iter([doorway()]), iter([doorway(dx=24)])],
            ),
            patch.object(vision, "_load_net"),
            patch.object(vision, "_person_score", return_value=0.0),
            patch.object(stop, "wait"),
        ):
            vision.monitor(
                "source", MODEL, FULL, 0.35, 10, emit, stop, motion_pixels=2.0
            )
        self.assertEqual(reports, [False, None, False, None])

    def test_failed_reader_is_released(self):
        with patch.object(cv2, "VideoCapture") as factory:
            capture = factory.return_value
            capture.read.side_effect = cv2.error("private camera URL")
            self.assertEqual(list(vision._frames("rtsp://test", threading.Event())), [])
            capture.release.assert_called_once()

    def test_retry_and_slow_inference_do_not_replay_a_backlog(self):
        stop, release = threading.Event(), threading.Event()
        reports = []

        def stream():
            yield "first"
            yield "stale"
            release.set()

        def detect(net, frame, roi):
            self.assertTrue(release.wait(2))
            return float(frame == "first")

        def emit(value):
            reports.append(value)
            if len(reports) >= 3:
                stop.set()

        with (
            patch.object(vision, "_frames", side_effect=[iter(()), stream()]),
            patch.object(vision, "_person_score", side_effect=detect) as infer,
            patch.object(vision, "_verify", return_value=b"stub"),
            patch.object(cv2.dnn, "readNetFromONNX"),
            patch.object(vision.time, "monotonic", side_effect=[0.0, 1.0, 1.1, 1.3]),
            patch.object(stop, "wait"),
        ):
            vision.monitor("rtsp://test", Mock(), FULL, 0.35, 10, emit, stop)
            self.assertEqual(reports, [None, True, None])
            infer.assert_called_once()

    @unittest.skipUnless(MODEL.is_file(), "Install the OpenCV Zoo model first")
    def test_real_decoder_and_model_on_blank_test_clip(self):
        with TemporaryDirectory() as folder:
            clip = str(Path(folder) / "blank.avi")
            writer = cv2.VideoWriter(
                clip, cv2.VideoWriter_fourcc(*"MJPG"), 10, (64, 48)
            )
            self.assertTrue(writer.isOpened())
            writer.write(np.zeros((48, 64, 3), dtype=np.uint8))
            writer.release()
            stop = threading.Event()
            reports = []

            def emit(value):
                reports.append(value)
                if value is None:
                    stop.set()

            vision.monitor(clip, MODEL, FULL, 0.35, 10, emit, stop)
            self.assertEqual(reports, [False, None])
