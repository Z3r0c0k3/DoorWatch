"""Synthetic fixtures for the fixed 16:9 doorway. No camera or model needed."""

import unittest

try:
    import cv2
    import numpy as np

    from doorwatch.motion import GapMotion
except ModuleNotFoundError as exc:
    if exc.name not in {"cv2", "numpy"}:
        raise
    raise unittest.SkipTest("Run with --extra vision") from exc


def doorway(dx=0, dy=0, *, infrared=False):
    """Only the door slab moves. The jamb and sill stay in camera coordinates."""
    image = np.full((720, 1280, 3), 10 if infrared else 4, dtype=np.uint8)
    side, sill, door = (
        ((87,) * 3, (103,) * 3, (184,) * 3)
        if infrared
        else ((34, 78, 122), (87, 116, 155), (89, 145, 188))
    )

    def paint(points, color, shift=(0, 0)):
        pixels = np.rint(np.array(points) * (1280, 720)) + shift
        cv2.fillPoly(image, [pixels.astype(np.int32)], color)

    paint(
        [
            (0, 0),
            (0.145, 0),
            (0.119, 0.25),
            (0.11, 0.5),
            (0.119, 0.75),
            (0.138, 0.95),
            (0.145, 1),
            (0, 1),
        ],
        side,
    )
    paint(
        [
            (0, 0.95),
            (0.3, 0.95),
            (0.5, 0.90),
            (0.7, 0.82),
            (0.8, 0.764),
            (0.88, 0.71),
            (1, 0.62),
            (1, 1),
            (0, 1),
        ],
        sill,
    )
    paint(
        [
            (0.215, -0.1),
            (0.205, 0.075),
            (0.195, 0.25),
            (0.191, 0.45),
            (0.199, 0.65),
            (0.216, 0.846),
            (0.3, 0.843),
            (0.5, 0.809),
            (0.7, 0.742),
            (0.8, 0.696),
            (0.88, 0.651),
            (1.1, 0.495),
            (1.1, -0.1),
        ],
        door,
        (dx, dy),
    )
    if infrared:
        cv2.circle(image, (655, 338), 110, (255, 255, 255), -1)
    return image


class MotionTests(unittest.TestCase):
    def setUp(self):
        self.detector = GapMotion(motion_pixels=2.0, gap_area=50)
        self.base = doorway()
        self.assertIsNone(self.detector.update(self.base))

    def test_idle_and_whole_scene_changes_set_a_quiet_baseline(self):
        brighter = cv2.add(self.base, (42, 42, 42, 0))
        for frame in (
            self.base.copy(),
            brighter,
            brighter,
            doorway(infrared=True),
            self.base,
        ):
            self.assertIsNone(self.detector.update(frame))
        self.assertEqual(self.detector.update(doorway(dx=3)), "door")

    def test_two_pixel_horizontal_door_motion(self):
        self.assertEqual(self.detector.update(doorway(dx=2)), "door")

    def test_vertical_door_motion(self):
        self.assertEqual(self.detector.update(doorway(dy=-3)), "door")

    def test_large_door_motion(self):
        self.assertEqual(self.detector.update(doorway(dx=32)), "door")

    def test_small_camera_shake_is_not_door_motion(self):
        for dx, dy in [(2, 0), (-2, 0), (0, 3), (1, -1)]:
            with self.subTest(dx=dx, dy=dy):
                self.assertIsNone(
                    self.detector.update(np.roll(self.base, (dy, dx), axis=(0, 1)))
                )

    def test_motion_does_not_repeat_on_a_still_frame(self):
        moved = doorway(dx=4)
        self.assertEqual(self.detector.update(moved), "door")
        self.assertIsNone(self.detector.update(moved))

    def test_slow_drift_accumulates(self):
        self.assertIsNone(self.detector.update(doorway(dx=1)))
        self.assertEqual(self.detector.update(doorway(dx=2)), "door")

    def test_distant_movement_in_left_gap_is_ignored(self):
        frame = self.base.copy()
        frame[105:117, 200:212] = 92
        self.assertIsNone(self.detector.update(frame))
        frame[60:300, 120:230] = 170
        self.assertIsNone(self.detector.update(frame))

    def test_small_object_in_lower_center_gap(self):
        frame = self.base.copy()
        frame[600:612, 715:727] = 92
        self.assertEqual(self.detector.update(frame), "gap")

    def test_object_present_while_panel_moves_takes_priority_over_wind(self):
        for infrared in (True, False):
            for dx, dy in ((2, 0), (-2, -3), (0, 6)):
                with self.subTest(infrared=infrared, dx=dx, dy=dy):
                    detector = GapMotion()
                    self.assertIsNone(detector.update(doorway(infrared=infrared)))
                    frame = doorway(dx, dy, infrared=infrared)
                    frame[605:617, 715:727] = 92
                    self.assertEqual(detector.update(frame), "gap")
                    self.assertIsNone(detector.update(frame.copy()))

    def test_small_object_in_curved_gap_in_infrared(self):
        frame = doorway(infrared=True)
        self.assertIsNone(self.detector.update(frame))
        frame = frame.copy()
        frame[484:496, 1120:1132] = 100
        self.assertEqual(self.detector.update(frame), "gap")

    def test_timestamp_reflection_and_isolated_noise(self):
        frame = self.base.copy()
        frame[6:42, 0:440] = 255
        cv2.circle(frame, (640, 340), 115, (255, 255, 255), -1)
        frame[120:450:12, 200] = 255
        self.assertIsNone(self.detector.update(frame))

    def test_resolution_switch_resets_history(self):
        frame = cv2.resize(doorway(dx=20), (640, 360))
        self.assertIsNone(self.detector.update(frame))
        self.assertIsNone(self.detector.update(frame.copy()))


def current_view(dx=0, dy=0, light=0, rim=70):
    """Measured C200E night view. The sill has two parallel reflective ridges."""
    image = np.full((720, 1280), 10, np.uint8)
    cv2.fillPoly(
        image,
        [
            np.array(
                [
                    (0, 0),
                    (110, 0),
                    (71, 220),
                    (58, 350),
                    (63, 490),
                    (83, 620),
                    (100, 719),
                    (0, 719),
                ]
            )
        ],
        90,
    )
    if light:
        # Distant doorway visible on the left. A smooth light gradient
        # reaches the floor, without changing this door's position.
        yy, xx = np.indices(image.shape)
        lit = np.clip(1.0 - xx / 1200 - np.maximum(yy - 180, 0) / 1050, 0, 1)
        image = np.where(image == 10, 10 + light * lit, image).astype(np.uint8)
        cv2.rectangle(image, (110, 80), (162, 268), 155, -1)
    sill = np.array(
        [
            (0, 703),
            (340, 702),
            (400, 696),
            (500, 685),
            (600, 667),
            (700, 644),
            (800, 618),
            (900, 591),
            (1000, 552),
            (1100, 509),
            (1279, 431),
            (1279, 740),
            (0, 740),
        ]
    )
    cv2.fillPoly(image, [sill], rim)
    cv2.fillPoly(image, [sill + (0, 11)], 155)
    door = np.array(
        [
            (210, -50),
            (182, 155),
            (172, 310),
            (172, 380),
            (176, 445),
            (184, 510),
            (190, 555),
            (200, 598),
            (330, 595),
            (400, 590),
            (480, 583),
            (560, 574),
            (640, 561),
            (720, 548),
            (800, 531),
            (856, 519),
            (950, 496),
            (1100, 454),
            (1400, 356),
            (1400, -50),
        ]
    )
    cv2.fillPoly(image, [door + (dx, dy)], 175)
    return cv2.cvtColor(image, cv2.COLOR_GRAY2BGR)


class CurrentViewTests(unittest.TestCase):
    def setUp(self):
        self.base = current_view()
        self.detector = GapMotion()
        self.assertIsNone(self.detector.update(self.base))

    def test_other_room_lights_and_double_rim_reflection(self):
        for light, rim in [(0, 122), (80, 115), (145, 107), (75, 96), (0, 70)]:
            with self.subTest(light=light, rim=rim):
                self.assertIsNone(
                    self.detector.update(current_view(light=light, rim=rim))
                )

    def test_left_wall_and_adjacent_door_only(self):
        for level in [85, 140, 220]:
            frame = self.base.copy()
            frame[60:310, 96:160] = level
            frame[320:550, 85:150] = level
            self.assertIsNone(self.detector.update(frame))

    def test_reflection_brighter_than_the_real_edge_appears_and_disappears(self):
        frame = self.base.copy()
        for y in range(320, 560):
            door = np.argmax(frame[y, :, 0] == 175)
            frame[y, door - 28 : door - 7] = 228
        self.assertIsNone(self.detector.update(frame))
        detector = GapMotion()
        self.assertIsNone(detector.update(frame))
        self.assertIsNone(detector.update(self.base))

    def test_actual_two_pixel_movement_on_both_axes(self):
        for dx, dy in [(2, 0), (-2, 0), (0, 2), (0, -2)]:
            with self.subTest(dx=dx, dy=dy):
                self.assertEqual(self.detector.update(current_view(dx, dy)), "door")
                self.assertEqual(self.detector.update(self.base), "door")

    def test_swaying_panel_edge_crossing_previous_gap_does_not_fake_an_object(self):
        for dy in (3, -3, 15, -12, 26, -29, 3, 0):
            with self.subTest(dy=dy):
                frame = current_view(dy=dy)
                self.assertEqual(self.detector.update(frame), "door")
                self.assertLess(self.detector.area, self.detector.gap_area)

    def test_head_and_panel_move_in_same_exposure(self):
        frame = current_view(dx=4, dy=-2)
        cv2.ellipse(frame, (858, 553), (32, 16), -14, 0, 360, (58, 58, 58), -1)
        self.assertEqual(self.detector.update(frame), "gap")
        self.assertIsNone(self.detector.update(frame))

    def test_head_visible_in_lower_gap_only(self):
        frame = self.base.copy()
        cv2.ellipse(frame, (858, 553), (32, 16), -14, 0, 360, (58, 58, 58), -1)
        self.assertEqual(self.detector.update(frame), "gap")
        self.assertIsNone(self.detector.update(frame))

    def test_common_camera_motion_and_brightness_change(self):
        frame = current_view(rim=100)
        for dx, dy in [(3, 0), (0, 3), (-2, 2)]:
            shifted = np.roll(frame, (dy, dx), axis=(0, 1))
            self.assertIsNone(self.detector.update(shifted))
