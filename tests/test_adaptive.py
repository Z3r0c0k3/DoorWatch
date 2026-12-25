"""Variable resting positions of the door in the same C200E view."""

import unittest

from tests.test_motion import GapMotion, current_view, cv2, np


class AdaptiveGapTests(unittest.TestCase):
    def test_panel_and_motion_guides_follow_a_shift_in_camera_framing(self):
        for dx, dy in [(0, 0), (110, -35), (-45, -44), (0, -105)]:
            with self.subTest(dx=dx, dy=dy):
                frame = cv2.warpAffine(
                    current_view(),
                    np.float32([[1, 0, dx], [0, 1, dy]]),
                    (1280, 720),
                    borderMode=cv2.BORDER_REPLICATE,
                )
                detector = GapMotion()
                self.assertIsNone(detector.update(frame))
                panel = np.array(detector.door_polygon, np.float32) * np.float32(
                    [1280, 720]
                )
                self.assertGreater(
                    cv2.pointPolygonTest(panel, (540 + dx, 330 + dy), False), 0
                )
                self.assertLess(
                    cv2.pointPolygonTest(panel, (130 + dx, 370 + dy), False), 0
                )
                self.assertLess(
                    cv2.pointPolygonTest(panel, (680 + dx, 610 + dy), False), 0
                )
                side, bottom = detector.guides
                self.assertAlmostEqual(
                    np.interp(
                        380 + dy,
                        np.array(side)[:, 1] * 720,
                        np.array(side)[:, 0] * 1280,
                    ),
                    172 + dx,
                    delta=4,
                )
                self.assertAlmostEqual(
                    np.interp(
                        680 + dx,
                        np.array(bottom)[:, 0] * 1280,
                        np.array(bottom)[:, 1] * 720,
                    ),
                    555 + dy,
                    delta=4,
                )

    def test_large_diagonal_motion_relocates_the_panel(self):
        detector = GapMotion()
        detector.update(current_view())
        for dx, dy in [(55, 0), (100, -45), (152, -76), (0, 0)]:
            frame = current_view(dx=dx, dy=dy)
            self.assertEqual(detector.update(frame), "door")
            self.assertTrue(detector.door_polygon)
            self.assertIsNone(detector.update(frame))

    def test_horizontal_stripe_alone_is_not_a_door(self):
        frame = np.full((720, 1280, 3), 165, np.uint8)
        frame[520:630] = 10
        detector = GapMotion()
        self.assertIsNone(detector.update(frame))
        self.assertFalse(detector.door_polygon)
        self.assertFalse(detector.gap_polygon)

    def settle(self, detector, frame):
        for _ in range(6):
            self.assertIsNone(detector.update(frame))

    def test_startup_uses_the_actual_opening_without_an_alert(self):
        for dy in (-36, 0, 24):
            with self.subTest(dy=dy):
                detector = GapMotion()
                self.settle(detector, current_view(dy=dy))
                points = np.array(detector.gap_polygon, np.float32)
                self.assertGreaterEqual(len(points), 3)
                self.assertTrue(((0 <= points) & (points <= 1)).all())
                points *= (1280, 720)
                self.assertGreater(cv2.pointPolygonTest(points, (854, 570), False), 0)
                # The door covers this point at the two narrower positions.
                inside = cv2.pointPolygonTest(points, (854, 513), False) > 0
                self.assertEqual(inside, dy == -36)

    def test_reflection_on_slab_in_previously_open_space_is_ignored(self):
        detector = GapMotion()
        frame = current_view(dy=24)
        self.settle(detector, frame)
        lit = frame.copy()
        patch = lit[450:540, 920:1040]
        patch[patch == 175] = 244
        self.assertIsNone(detector.update(lit))
        self.assertIsNone(detector.update(frame))

    def test_door_alert_then_object_in_newly_opened_space(self):
        detector = GapMotion()
        self.settle(detector, current_view())
        wider = current_view(dy=-36)
        self.assertEqual(detector.update(wider), "door")
        self.settle(detector, wider)
        head = wider.copy()
        cv2.ellipse(head, (854, 513), (18, 8), -13, 0, 360, (65, 65, 65), -1)
        self.assertEqual(detector.update(head), "gap")
        self.assertIsNone(detector.update(head))

    def test_automatic_alignment_does_not_swallow_gradual_opening(self):
        detector = GapMotion(motion_pixels=2)
        self.settle(detector, current_view(dy=-20))
        self.assertIsNone(detector.update(current_view(dy=-21)))
        self.assertEqual(detector.update(current_view(dy=-22)), "door")

    def test_different_resting_positions_in_one_connection(self):
        detector = GapMotion()
        self.settle(detector, current_view())
        initial = detector.gap_px
        for dy in (-28, 12, -11, 0):
            frame = current_view(dy=dy)
            self.assertEqual(detector.update(frame), "door")
            self.settle(detector, frame)
            self.assertAlmostEqual(detector.gap_px, initial - dy, delta=2)

    def test_small_object_does_not_move_guides_or_absorb_slow_opening(self):
        detector = GapMotion()
        self.settle(detector, current_view())
        original = detector.gap_polygon
        frame = current_view(dy=-1)
        frame[554:568, 851:865] = 69
        self.assertEqual(detector.update(frame), "gap")
        self.assertEqual(detector.gap_polygon, original)
        self.assertEqual(detector.update(current_view(dy=-2)), "door")

    def test_missing_edges_and_reacquisition(self):
        detector = GapMotion()
        unknown = np.full((720, 1280, 3), 95, np.uint8)
        self.settle(detector, unknown)
        self.assertIsNone(detector.gap_px)
        self.assertFalse(detector.gap_polygon)
        self.settle(detector, current_view())
        self.assertTrue(detector.gap_polygon)
        for _ in range(4):
            detector.update(current_view(dy=135))
        self.assertIsNone(detector.gap_px)
        self.assertFalse(detector.gap_polygon)
        self.settle(detector, current_view(dy=24))
        self.assertTrue(detector.gap_polygon)
