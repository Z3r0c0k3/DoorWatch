"""Detect the visible door panel and its opening in the fixed C200E view."""

from dataclasses import dataclass
from functools import cache

import cv2
import numpy as np

SIZE = (1280, 720)
_W, _H = SIZE


def _normalized(points):
    return tuple((float(x / _W), float(y / _H)) for x, y in points)


def gradient(profiles):
    return cv2.subtract(profiles[:, 4:], profiles[:, :-4], dtype=cv2.CV_32F)


@cache
def _triples(count):
    # Deterministic RANSAC. Avoid nearly coincident points on a curved edge.
    samples = np.random.default_rng(42).integers(count, size=(256, 3))
    samples.sort(axis=1)
    return samples[np.min(np.diff(samples, axis=1), axis=1) > count * 0.07]


def _curve(axis, positions, valid):
    """Find a long continuous boundary despite reflections and partial occlusion."""
    x, y = axis[valid], positions[valid]
    required = int(0.48 * len(axis))
    if len(x) < required:
        return None
    # Test quadratic curves through separated triples, then refit the consensus.
    a, b, c = _triples(len(x)).T
    left = (y[b] - y[a]) / (x[b] - x[a])
    right = (y[c] - y[b]) / (x[c] - x[b])
    bend = (right - left) / (x[c] - x[a])
    dx = x - x[a, None]
    predicted = y[a, None] + dx * (left[:, None] + bend[:, None] * (x - x[b, None]))
    matches = np.abs(predicted - y) <= 4
    keep = matches[matches.sum(axis=1).argmax()]
    if keep.sum() < required or np.ptp(x[keep]) < 0.46 * np.ptp(axis):
        return None
    return np.polyfit(x[keep], y[keep], 2)


def _peak_curve(axis, strength, start):
    return _curve(axis, strength.argmax(axis=1) + start + 2, strength.max(axis=1) >= 14)


@dataclass
class DoorShape:
    polygon: tuple
    guides: tuple
    gap: tuple
    gap_px: int
    left: np.ndarray
    base: np.ndarray
    # Search pixels are derived from this panel, not absolute camera positions.
    side_rows: np.ndarray
    side_cols: np.ndarray
    jamb_end: int
    bottom_cols: np.ndarray
    bottom_rows: np.ndarray
    sill_rows: np.ndarray

    def profiles(self, gray):
        # The jamb can be far from the door when the gap widens.
        return (
            gradient(gray[self.side_rows, self.side_cols]),
            np.maximum(-gradient(gray[self.side_rows[:, 0], : self.jamb_end]), 0),
            -gradient(gray[self.bottom_rows, self.bottom_cols]),
            np.maximum(gradient(gray[self.sill_rows, self.bottom_cols]), 0),
        )


def _window(centers, start, stop, limit):
    samples = np.rint(centers).astype(np.int32)[:, None] + np.arange(start, stop)
    return samples.clip(0, limit - 1)


def detect_door(gray):
    """Locate the large panel that extends past the top and right image borders."""
    # Search across the view for a light-to-dark boundary *below* the panel.
    # Ignore the clock and the highly reflective upper part of the scene.
    columns = np.arange(_W // 10, _W - 48, 8)
    y0 = _H // 3
    vertical = gradient(gray[y0:, columns].T)
    base = _peak_curve(columns, -vertical, y0)
    if base is None:
        return None
    level = np.polyval(base, _W * 0.24)
    if not 0.45 * _H < level < 0.96 * _H:
        return None
    # The left edge has opposite polarity. Fit the lower part, below the
    # opening into the other room. Extend both curves to their intersection.
    rows = np.arange(round(level * 0.47), round(level * 0.94), 5)
    left = _peak_curve(rows, gradient(gray[rows, : _W // 2]), 0)
    if left is None:
        return None
    for _ in range(4):
        corner = np.polyval(left, level)
        level = np.polyval(base, corner)
    if not (24 < corner < _W * 0.47 and _H * 0.45 < level < _H * 0.98):
        return None

    # Reconstruct the visible silhouette. Reject unrelated high-contrast
    # stripes and curves that cannot bound a panel in this camera pose.
    sy = np.linspace(0, level, 32)
    sx = np.polyval(left, sy)
    bx = np.linspace(corner, _W - 1, 42)
    by = np.polyval(base, bx)
    if (
        np.ptp(sx) > _W * 0.22
        or np.min(by) < _H * 0.2
        or np.max(by) >= _H
        or np.max(np.diff(by)) > 5
    ):
        return None
    outline = np.vstack(
        (
            np.column_stack((sx.clip(0, _W - 1), sy)),
            np.column_stack((bx, by)),
            (_W - 1, 0),
        )
    )
    if not 0.25 < cv2.contourArea(outline.astype(np.float32)) / (_W * _H) < 0.9:
        return None

    # A separate, rising contour must bound the other side of the dark gap.
    # Prefer the first lip of the double sill even when the second is brighter.
    inner = columns > corner + 24
    x = columns[inner]
    below = np.arange(vertical.shape[1]) + y0 > np.polyval(base, x)[:, None] + 9
    rises = np.where(below, vertical[inner], 0)
    threshold = np.maximum(12, 0.20 * rises.max(axis=1, keepdims=True))
    hits = rises >= threshold
    sill = _curve(x, hits.argmax(axis=1) + y0 + 2, hits.any(axis=1))
    if sill is None:
        return None

    # Retain the same part of the opening relative to the panel as it moves.
    span = _W - corner
    middle = corner + 0.56 * span
    height = round(np.polyval(sill, middle) - np.polyval(base, middle))
    if not 18 <= height <= 0.40 * _H:
        return None
    upper, lower = [], []
    for x in np.linspace(corner + 0.26 * span, corner + 0.87 * span, 25):
        top, bottom = np.polyval(base, x), np.polyval(sill, x)
        if bottom - top < 18 or bottom >= _H:
            break
        margin = np.clip((bottom - top) * 0.18, 5, 14)
        upper.append((x, top + margin))
        lower.append((x, bottom - margin))
    if not upper or upper[-1][0] < middle:
        return None

    ys = np.arange(round(0.55 * level), round(0.92 * level), 5)
    xs = np.arange(round(corner + 0.18 * span), round(corner + 0.61 * span), 8)
    side, bottom = np.polyval(left, ys), np.polyval(base, xs)
    return DoorShape(
        polygon=_normalized(outline),
        guides=(_normalized(zip(side, ys)), _normalized(zip(xs, bottom))),
        gap=_normalized(upper + lower[::-1]),
        gap_px=height,
        left=left,
        base=base,
        side_rows=ys[:, None],
        side_cols=_window(side, -72, 110, _W),
        jamb_end=max(28, int(side.min()) - 16),
        bottom_cols=xs[:, None],
        bottom_rows=_window(bottom, -104, 67, _H),
        sill_rows=_window(np.polyval(sill, xs), -29, 36, _H),
    )
