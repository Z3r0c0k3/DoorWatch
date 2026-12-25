"""Detect small displacements of the door and local contrast changes in the gap."""

from dataclasses import dataclass

import cv2
import numpy as np

from .layout import SIZE, detect_door

_OPEN = np.ones((3, 3), np.uint8)
_LIGHT_WINDOW = (131, 131)


def _gap_mask(polygon, *, overlap=None, shift=(0, 0)):
    outline = np.rint(np.asarray(polygon) * SIZE).astype(np.int32)
    x, y, w, h = cv2.boundingRect(outline)
    region = np.s_[y : y + h, x : x + w]
    mask = np.zeros((h, w), np.uint8)
    cv2.fillPoly(mask, [outline], 255, offset=(-x, -y))
    if overlap is not None:
        # A moving panel can cover part of the original band. Its edge
        # must not masquerade as a new object peeking through the opening.
        visible = np.zeros_like(mask)
        other = np.rint(np.asarray(overlap) * SIZE).astype(np.int32)
        dx, dy = shift
        cv2.fillPoly(visible, [other], 255, offset=(-x - dx, -y - dy))
        mask &= visible
    weight = (mask > 0).astype(np.float32)
    count = cv2.boxFilter(weight, -1, _LIGHT_WINDOW, normalize=False)
    return region, mask, weight, np.maximum(count, 1)


def _consistent(offsets, valid):
    if valid.sum() < 0.65 * len(valid):
        return None
    offsets = offsets[valid]
    median = float(np.median(offsets))
    if np.count_nonzero(np.abs(offsets - median) <= 1) < len(valid) * 0.60:
        return None
    return median


def _fixed_shift(old, new):
    # The sill has two parallel ridges. Light from the next room can swap
    # which one is brighter. Match the full profile over small camera shifts.
    limit = 6
    template = old[:, limit:-limit]
    windows = np.lib.stride_tricks.sliding_window_view(new, template.shape[1], axis=1)
    dot = np.einsum("ij,ikj->ik", template, windows)
    power = np.einsum("ikj,ikj->ik", windows, windows)
    energy = np.einsum("ij,ij->i", template, template)[:, None] * power
    score = dot / np.sqrt(np.maximum(energy, 1))
    valid = (template.max(axis=1) >= 14) & (score.max(axis=1) >= 0.65)
    return _consistent(score.argmax(axis=1) - limit, valid)


def _movement(old, new, panel_shift):
    before, frame_before = old
    after, frame_after = new
    fixed = _fixed_shift(frame_before, frame_after)
    if fixed is None:
        return 0.0, None
    # A newly lit strip inside the gap can become the strongest edge.
    # A real move must remove the old edge and create one at the new position.
    rows = np.arange(len(before))
    a, b = before.argmax(axis=1), after.argmax(axis=1)
    old_peak, new_peak = before[rows, a], after[rows, b]
    valid = (old_peak >= 14) & (new_peak >= 14)
    jump = np.abs(b - a) > 3
    old_remains = after[rows, a] >= 0.6 * old_peak
    new_existed = before[rows, b] >= 0.6 * new_peak
    valid &= ~(jump & (old_remains | new_existed))
    moving = _consistent(b - a, valid)
    # A large swing can leave the old scan window or change the slope.
    # Use the newly detected panel only if the old edge really disappeared.
    if (
        moving is None
        and panel_shift is not None
        and abs(panel_shift) >= 5
        and np.mean((old_peak >= 14) & ~old_remains & ~new_existed) >= 0.65
    ):
        moving = panel_shift
    if moving is None or not moving:
        return 0.0, fixed
    # A change of the fixed edge alone must never open a door alert.
    return min(abs(moving), abs(moving - fixed)), fixed


def _object_area(gray, reference, monochrome, band, *, moving=False):
    # Remove slowly varying light *within the visible band only*. A single
    # global offset misses the light gradient from a door opening to the left.
    region, mask, weight, count = band
    delta = cv2.subtract(gray[region], reference[region], dtype=cv2.CV_32F)
    local = cv2.boxFilter(delta * weight, -1, _LIGHT_WINDOW, normalize=False) / count
    diff = cv2.convertScaleAbs(delta - local)
    threshold = 12 if monochrome else 16
    changed = cv2.bitwise_and(cv2.compare(diff, threshold, cv2.CMP_GE), mask)
    if moving and cv2.countNonZero(changed):
        # During a swing, a disappearing object or newly visible blank
        # background should not escalate the door's own motion to Red.
        values = gray[region].astype(np.float32)
        average = cv2.boxFilter(values * weight, -1, _LIGHT_WINDOW, normalize=False)
        contrast = cv2.convertScaleAbs(values - average / count)
        changed &= cv2.compare(contrast, threshold, cv2.CMP_GE)
    changed = cv2.morphologyEx(changed, cv2.MORPH_OPEN, _OPEN)
    if not cv2.countNonZero(changed):
        return 0
    _, _, stats, _ = cv2.connectedComponentsWithStats(changed)
    return int(stats[1:, cv2.CC_STAT_AREA].max(initial=0))


@dataclass
class _Reference:
    shape: tuple
    gray: np.ndarray
    monochrome: bool
    edges: tuple


class GapMotion:
    def __init__(self, motion_pixels=2.0, gap_area=50):
        self.motion_pixels = motion_pixels
        self.gap_area = gap_area
        self.reference = None
        self.displacement = 0.0
        self.area = 0
        self.shape = None
        self.door_polygon = ()
        self.guides = ()
        self.gap_polygon = ()
        self.gap_px = None
        self._band = None
        self._lost = 0

    def _anchor(self, current, panel):
        self._lost = 0
        self.shape = panel
        if self.shape is None:
            self.reference = None
            self.guides = self.door_polygon = self.gap_polygon = ()
            self.gap_px = self._band = None
            return
        self.door_polygon = self.shape.polygon
        self.guides = self.shape.guides
        self.gap_polygon = self.shape.gap
        self.gap_px = self.shape.gap_px
        self._band = _gap_mask(self.gap_polygon)
        current.edges = self.shape.profiles(current.gray)
        self.reference = current

    def update(self, frame) -> str | None:
        self.displacement, self.area = 0.0, 0
        sample = frame[::20, ::20].astype(np.int16)
        monochrome = np.mean(np.abs(sample[:, :, 0] - sample[:, :, 2])) < 4
        gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
        if gray.shape != SIZE[::-1]:
            gray = cv2.resize(gray, SIZE)
        gray = cv2.GaussianBlur(gray, (5, 5), 0)
        ref = self.reference
        current = _Reference(frame.shape, gray, monochrome, ())
        panel = detect_door(gray)
        if ref is None or ref.shape != frame.shape or ref.monochrome != monochrome:
            self._anchor(current, panel)
            return None

        # Don't mistake a day/night exposure step for an object in the gap.
        global_change = cv2.absdiff(ref.gray[::16, ::16], gray[::16, ::16])
        if np.mean(global_change > 28) > 0.60:
            self._anchor(current, panel)
            return None

        # Fit the object on every frame, but compare against the last anchor.
        # Letting the pivot follow every one-pixel change would hide slow motion.
        current.edges = self.shape.profiles(gray)
        sx = sy = None
        if panel is not None:
            ys, xs = self.shape.side_rows, self.shape.bottom_cols
            sx = float(np.median(np.polyval(panel.left - self.shape.left, ys)))
            sy = float(np.median(np.polyval(panel.base - self.shape.base, xs)))
        dx, jamb = _movement(ref.edges[:2], current.edges[:2], sx)
        dy, sill = _movement(ref.edges[2:], current.edges[2:], sy)
        self.displacement = max(dx, dy)
        # A small translation of the entire camera also shifts the two fixed
        # edges. Realign before comparing the narrow, high-contrast opening.
        tx = round(jamb or 0)
        ty = round((sill or 0) - 0.20 * tx)
        if tx or ty:
            gray = cv2.warpAffine(
                gray,
                np.float32([[1, 0, -tx], [0, 1, -ty]]),
                SIZE,
                flags=cv2.INTER_NEAREST,
                borderMode=cv2.BORDER_REPLICATE,
            )

        if self.displacement >= self.motion_pixels:
            if panel is not None:
                overlap = _gap_mask(self.gap_polygon, overlap=panel.gap, shift=(tx, ty))
                self.area = _object_area(
                    gray, ref.gray, monochrome, overlap, moving=True
                )
            self._anchor(current, panel)
            return "gap" if self.area >= self.gap_area else "door"
        self.area = _object_area(gray, ref.gray, monochrome, self._band)
        # A head can hide an edge. Test the old opening before declaring
        # tracking lost. Do not leave a stale mask after a large excursion.
        self._lost = self._lost + 1 if panel is None else 0
        if self._lost >= 3:
            self._anchor(current, panel)
        if self.area >= self.gap_area:
            # Do not let an object change the door's position or reset slow
            # movement. Only update the appearance inside the aligned image.
            ref.gray = gray
            return "gap"
        # Keep the reference across sub-threshold frames, so a door opening
        # slowly by one pixel per frame still triggers at the configured distance.
        return None
