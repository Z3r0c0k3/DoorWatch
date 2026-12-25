import stat
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest.mock import Mock, patch

from doorwatch import region
from doorwatch.config import ServerConfig

ROI = (0.1, 0.2, 0.8, 0.9)
SAMPLE = (
    b"\xef\xbb\xbf# roi = [0,0,0,0]\r\nsource = 'rtsp://test'\r\n"
    b"token = 'test-token-for-region-only'\r\n"
    b"layout = 'door_gap'\r\n"
    b"  roi \t= [0,0,1,1]   # doorway\r\nfps = 10"
)


class RegionTests(unittest.TestCase):
    def setUp(self):
        folder = self.enterContext(TemporaryDirectory())
        self.path = Path(folder) / "server.toml"
        self.path.write_bytes(SAMPLE)
        self.path.chmod(0o600)

    def test_drag_in_both_directions_clips_to_canvas(self):
        self.assertEqual(region._rectangle((80, 45), (10, 10), 100, 50), ROI)
        self.assertEqual(region._rectangle((-20, 0), (130, 51), 100, 50), (0, 0, 1, 1))
        self.assertIsNone(region._rectangle((1, 2), (1, 5), 100, 50))

    def test_gap_overlay_scales_with_image_and_stays_separate_from_person_roi(self):
        canvas = Mock()
        polygon = ((0, 0), (0.1, 0), (0.1, 0.8), (1, 0.8), (1, 1), (0, 1))
        motion = SimpleNamespace(
            door_polygon=(),
            gap_polygon=polygon,
            guides=(((0.13, 0.5), (0.15, 0.7)), ((0.3, 0.8), (0.6, 0.7))),
        )
        box = region._draw_regions(canvas, 100, 50, motion)
        self.assertIs(box, canvas.create_rectangle.return_value)
        self.assertEqual(
            canvas.create_rectangle.call_args.kwargs["outline"], region._PERSON_COLOR
        )
        canvas.create_polygon.assert_called_once()
        args, style = canvas.create_polygon.call_args
        self.assertEqual(
            args[0], [(0, 0), (10, 0), (10, 40), (100, 40), (100, 50), (0, 50)]
        )
        self.assertEqual(style["fill"], "")
        self.assertEqual(style["outline"], region._GAP_COLOR)
        self.assertTrue(style["dash"])
        self.assertEqual(canvas.create_line.call_count, 2)
        for call in canvas.create_line.call_args_list:
            self.assertEqual(call.kwargs["fill"], region._EDGE_COLOR)

    def test_standard_layout_only_shows_person_rectangle(self):
        canvas = Mock()
        region._draw_regions(canvas, 100, 50, None)
        canvas.create_rectangle.assert_called_once()
        canvas.create_polygon.assert_not_called()
        canvas.create_line.assert_not_called()

    def test_only_array_is_changed(self):
        mode = stat.S_IMODE(self.path.stat().st_mode)
        region._save(self.path, SAMPLE, ROI)
        expected = SAMPLE.replace(b"[0,0,1,1]", b"[0.1, 0.2, 0.8, 0.9]")
        self.assertEqual(self.path.read_bytes(), expected)
        self.assertEqual(stat.S_IMODE(self.path.stat().st_mode), mode)
        self.assertEqual(list(self.path.parent.iterdir()), [self.path])

    def test_refuses_concurrent_edit(self):
        changed = SAMPLE + b"\n# new note"
        self.path.write_bytes(changed)
        with self.assertRaisesRegex(ValueError, "변경"):
            region._save(self.path, SAMPLE, ROI)
        self.assertEqual(self.path.read_bytes(), changed)
        self.assertEqual(list(self.path.parent.iterdir()), [self.path])

    def test_refuses_multiline_or_ambiguous_settings(self):
        for data in (
            b"roi = [0,0,\n1,1]",
            SAMPLE + b"\nroi = [0,0,1,1]",
            b"source = '''\nroi = [0,0,1,1]\n'''",
        ):
            self.path.write_bytes(data)
            with self.subTest(data=data), self.assertRaises(ValueError):
                region._save(self.path, data, ROI)
            self.assertEqual(self.path.read_bytes(), data)

    def test_closes_stream_before_selection_and_cancel_never_writes(self):
        closed = []
        config = ServerConfig.load(self.path)

        def frames(source, stop):
            try:
                yield "still"
                self.fail("Read more than one frame")
            finally:
                closed.append(True)

        def cancel(frame, initial, layout):
            self.assertTrue(closed)
            self.assertEqual(frame, "still")
            self.assertEqual(initial, config.roi)
            self.assertEqual(layout, config.layout)

        with (
            patch.dict(
                sys.modules, {"doorwatch.vision": SimpleNamespace(_frames=frames)}
            ),
            patch.object(region, "Path", return_value=self.path),
            patch.object(region, "_choose", side_effect=cancel),
            patch.object(region, "_save") as save,
        ):
            region.select_region(config)
        save.assert_not_called()

    def test_missing_frame_is_reported_without_source(self):
        vision = SimpleNamespace(_frames=lambda source, stop: (x for x in ()))
        with (
            patch.dict(sys.modules, {"doorwatch.vision": vision}),
            self.assertRaises(ValueError) as error,
        ):
            region._first_frame("rtsp://camera-private")
        self.assertNotIn("camera-private", str(error.exception))

    def test_failed_save_provides_coordinates_only(self):
        config = ServerConfig.load(self.path)
        with (
            patch.object(region, "Path", return_value=self.path),
            patch.object(region, "_first_frame"),
            patch.object(region, "_choose", return_value=ROI),
            patch.object(region, "_save", side_effect=PermissionError()),
            self.assertRaises(ValueError) as error,
        ):
            region.select_region(config)
        self.assertIn("roi = [0.1, 0.2, 0.8, 0.9]", str(error.exception))
        self.assertNotIn(config.token, str(error.exception))
