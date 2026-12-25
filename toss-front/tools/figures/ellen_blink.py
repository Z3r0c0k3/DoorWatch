"""Closed-eye POSITION morph for the original Ellen_Face mesh (before reindexing)."""

import numpy as np


# Ordered from the bridge of the nose to the outer corner. Each eye has a
# 25-vertex opening with a second, coincident rim on the white of the eye.
_UPPER = np.array([
    [874, 872, 869, 867, 866, 863, 861, 859, 858, 856, 854],
    [1044, 1042, 1039, 1037, 1036, 1034, 1085, 1083, 1082, 1080, 1078],
])
_LOWER = np.array([
    [874, 876, 878, 808, 809, 810, 811, 812, 813, 815, 816, 818, 847, 849, 852, 854],
    [1044, 1047, 1049, 1050, 1056, 1058, 1060, 1062, 1064, 1066, 1067, 1069, 1072, 1074, 1076, 1078],
])
_UPPER_SKIN = np.array([
    [873, 871, 870, 868, 865, 864, 862, 860, 857, 855, 853],
    [1043, 1041, 1040, 1038, 1035, 1026, 1033, 1084, 1081, 1079, 1077],
])
_LOWER_SKIN = np.array([
    [873, 875, 877, 807, 794, 793, 792, 791, 790, 814, 817, 826, 846, 848, 851, 853],
    [1043, 1046, 1048, 1051, 1055, 1057, 1059, 1061, 1063, 1065, 1068, 1070, 1071, 1073, 1075, 1077],
])


def blink_delta(positions):
    """Return float32 displacements in mesh-local space (+Y up, +Z forward)."""
    p = np.asarray(positions, dtype=np.float32)
    if p.shape != (2495, 3):
        raise ValueError("Expected the original 2495-vertex Ellen_Face mesh")
    delta = np.zeros_like(p)
    x, y, z = np.abs(p[:, 0]), p[:, 1], p[:, 2]
    inner, outer = _UPPER[0, [0, -1]]
    t = np.clip((x - x[inner]) / (x[outer] - x[inner]), 0, 1)
    bend = 4 * t * (1 - t)
    seam_y = y[inner] + (y[outer] - y[inner]) * t - 0.44 * bend
    seam_z = z[inner] + (z[outer] - z[inner]) * t + 0.07 * bend

    # The upper lid sweeps most of the distance. A tiny overlap covers the
    # difference between the upper and lower rims' triangle spacing.
    for rim, skin, sign in ((_UPPER, _UPPER_SKIN, -1), (_LOWER, _LOWER_SKIN, 1)):
        delta[rim, 1] = seam_y[rim] + sign * 0.021 * bend[rim] - y[rim]
        delta[rim, 2] = seam_z[rim] - sign * 0.008 * bend[rim] - z[rim]
        delta[skin] = delta[rim] * 0.44

    # Keep both sides of the UV split together. Recess the interior, so the
    # whites cannot intersect the skin when viewed from a slight angle.
    for side, first in enumerate((1547, 1661)):
        white = np.arange(first, first + 38)
        rim = np.concatenate((_UPPER[side], _LOWER[side, 1:-1]))
        distances = np.linalg.norm(p[rim, None] - p[white], axis=2)
        match = white[distances.argmin(axis=1)]
        if len(np.unique(match)) != len(rim) or distances.min(axis=1).max() > 0.0002:
            raise ValueError("Ellen_Face eye topology has changed")
        delta[match] = delta[rim]
        inside = np.setdiff1d(white, match)
        delta[inside, 2] = np.minimum(0, seam_z[inside] - 0.35 - z[inside])

    # Whole pupil islands include the red irises, black pupils and glints.
    # Keep their round shape during closure and let the lids occlude them.
    delta[2077:2335, 2] = -0.18

    # Preserve the original lash thickness and wing tips. Anchor each strip
    # to its own open contour, never squashing the brows or the whole face.
    for ids, rim, thickness, lift in (
        (np.r_[234:388, 419:567], _UPPER[0], 0.44, 0.054),
        (np.arange(188, 234), _LOWER[0], 0.60, 0.022),
    ):
        dy = y[ids] - np.interp(x[ids], x[rim], y[rim])
        dz = z[ids] - np.interp(x[ids], x[rim], z[rim])
        fade = np.clip(bend[ids] * 4, 0, 1)
        offset = np.maximum(dy * thickness, -0.055 + 0.12 * dy)
        delta[ids, 1] = (seam_y[ids] + offset - y[ids]) * fade
        delta[ids, 2] = (seam_z[ids] + lift + 0.42 * dz - z[ids]) * fade

    crease = np.arange(638, 682)
    delta[crease, 1] = 0.45 * np.interp(x[crease], x[_UPPER[0]], delta[_UPPER[0], 1])
    delta[crease, 2] = 0.38 * np.interp(x[crease], x[_UPPER[0]], delta[_UPPER[0], 2])
    return delta
