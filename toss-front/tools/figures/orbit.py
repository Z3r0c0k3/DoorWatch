"""Build Orbit, the little space bear. Run with Python 3.10+; no dependencies."""
import json
import struct
from math import cos, radians, sin, sqrt, tau
from pathlib import Path

OUT = Path(__file__).resolve().parents[2] / "apps/android/app/src/main/assets/figures/orbit.glb"
G = dict(asset=dict(version="2.0", generator="Orbit figure builder"), scene=0,
         scenes=[dict(nodes=[0])], nodes=[], meshes=[], materials=[],
         accessors=[], bufferViews=[], animations=[])
data = bytearray()
nodes = G["nodes"]


def accessor(rows, typ="VEC3", index=False, target=None):
    size = dict(SCALAR=1, VEC3=3, VEC4=4)[typ]
    payload = struct.pack("<" + ("H" if index else "f") * (len(rows) * size),
                          *(x for row in rows for x in row))
    data.extend(bytes(-len(data) % 4))
    view = dict(buffer=0, byteOffset=len(data), byteLength=len(payload))
    data.extend(payload)
    if target:
        view["target"] = target
    G["bufferViews"].append(view)
    acc = dict(bufferView=len(G["bufferViews"]) - 1, count=len(rows),
               type=typ, componentType=5123 if index else 5126)
    if typ == "SCALAR" or target == 34962:
        acc.update(min=list(map(min, zip(*rows))), max=list(map(max, zip(*rows))))
    G["accessors"].append(acc)
    return len(G["accessors"]) - 1


def sphere(n):
    # Longitude followed by colatitude gives an outward CCW surface.
    p = [(0, 1, 0)]
    for j in range(1, n // 2):
        t = tau * j / n
        p.extend((sin(t)*cos(tau*i/n), cos(t), sin(t)*sin(tau*i/n)) for i in range(n))
    p.append((0, -1, 0))
    faces = []
    for i in range(n):
        a, b = i + 1, (i + 1) % n + 1
        faces.append((0, b, a))
        for j in range(n//2 - 2):
            faces.extend(((a, b, a+n), (a+n, b, b+n)))
            a += n
            b += n
        faces.append((a, b, len(p)-1))
    for a, b, c in faces:
        x, y, z = p[a], p[b], p[c]
        assert sum(x[i]*(y[i-2]*z[i-1]-y[i-1]*z[i-2]) for i in range(3)) > 0
    pos = accessor(p, target=34962)
    return dict(attributes=dict(POSITION=pos, NORMAL=pos),
                indices=accessor([(i,) for f in faces for i in f], "SCALAR", True, 34963))


geometry = {n: sphere(n) for n in (16, 28, 48)}
meshes = {}


def paint(name, rgb, rough=.47):
    def linear(c):
        c = int(c, 16) / 255
        return c/12.92 if c <= .04045 else ((c+.055)/1.055)**2.4
    color = [linear(rgb[i:i+2]) for i in range(0, 6, 2)] + [1]
    G["materials"].append(dict(name=name, pbrMetallicRoughness=dict(
        baseColorFactor=color, metallicFactor=0, roughnessFactor=rough)))
    return len(G["materials"]) - 1


blue = paint("Blueberry", "3989FF")
sky = paint("Glacier", "83D9FF")
royal = paint("Cobalt", "245BDE")
white = paint("Porcelain", "FAFCFF")
silver = paint("Pearl", "C2D8FC")
cream = paint("Vanilla", "FFF6DC")
ink = paint("Midnight", "101C3B", .21)
pink = paint("Peach", "FF92AE")
gold = paint("Solar", "FFBF31", .34)
mint = paint("Turquoise", "37E6CC")
red = paint("Strawberry", "FF476B")
brown = paint("Biscuit", "DF8546")

zero = (0, 0, 0)
one = (1, 1, 1)


def quat(x=0, y=0, z=0):
    x, y, z = (radians(a)/2 for a in (x, y, z))
    sx, sy, sz, cx, cy, cz = sin(x), sin(y), sin(z), cos(x), cos(y), cos(z)
    return (sx*cy*cz - cx*sy*sz, cx*sy*cz + sx*cy*sz,
            cx*cy*sz - sx*sy*cz, cx*cy*cz + sx*sy*sz)


parents = []


def node(parent, name, at=zero, scale=one, rot=zero, mat=None):
    obj = dict(name=name, translation=at, scale=scale, rotation=quat(*rot))
    if mat is not None:
        res = 48 if max(scale) > .31 else (28 if max(scale) > .085 else 16)
        if (mat, res) not in meshes:
            meshes[mat, res] = len(G["meshes"])
            G["meshes"].append(dict(primitives=[dict(**geometry[res], material=mat)]))
        obj["mesh"] = meshes[mat, res]
    if parent is not None:
        nodes[parent].setdefault("children", []).append(len(nodes))
    parents.append(parent)
    nodes.append(obj)
    return len(nodes) - 1


def ball(parent, color, xyz, radius, tilt=0, name=""):
    return node(parent, name or G["materials"][color]["name"], xyz,
                (radius,)*3 if isinstance(radius, (int, float)) else radius, (0, 0, tilt), color)


def sparkle(parent, xyz, r, color=gold):
    root = node(parent, "Spark", xyz)
    ball(root, color, zero, (r*.39, r, r*.36))
    ball(root, color, zero, (r*.85, r*.37, r*.35))
    return root


root = node(None, "Orbit")
body = node(root, "Backbone", (0, -.37, 0))
head = node(body, "Neck", (0, .4, .015))
ball(body, royal, (0, -.007, -.21), (.44, .365, .176), name="Jetpack")
ball(body, white, (0, -.007, 0), (.403, .424, .314), name="Spacesuit")
ball(body, royal, (0, .263, .02), (.388, .114, .313), name="Collar")
ball(body, sky, (0, .28, .036), (.388, .08, .308))
ball(body, silver, (0, .032, .295), (.154, .142, .042))
ball(body, royal, (0, .032, .316), (.13, .119, .039))
sparkle(body, (0, .032, .354), .094)
ball(head, blue, (0, .345, 0), (.662, .532, .51), name="Blue bear")
ball(head, cream, (0, .205, .474), (.2, .137, .076), name="Muzzle")
ball(head, ink, (0, .266, .545), (.064, .043, .033), name="Nose")
ball(head, white, (-.019, .28, .576), (.013, .008, .005))
mouth = node(head, "Smile", (0, .16, .544))
ball(mouth, ink, zero, (.06, .04, .014))
ball(mouth, pink, (0, -.017, .01), (.039, .019, .009))

eyes, glints, arms, legs = {}, {}, {}, {}
for s in (-1, 1):
    side = "Left" if s < 0 else "Right"
    ear = node(head, side+" ear", (s*.46, .697, -.027))
    ball(ear, blue, zero, (.208, .209, .164))
    ball(ear, royal, (s*.007, .009, .075), (.148, .146, .113))
    ball(ear, sky, (s*.012, .011, .108), (.12, .117, .09))
    eye = eyes[s] = node(head, side+" eye", (s*.25, .378, .464), rot=(0, s*17, 0))
    ball(eye, ink, zero, (.072, .096, .041))
    gleam = glints[s] = node(eye, side+" twinkle")
    ball(gleam, white, (-.021, .034, .036), (.022, .024, .009))
    ball(gleam, white, (.027, -.028, .036), .009)
    node(head, side+" blush", (s*.391, .234, .4), (.09, .048, .025), (10, s*30, 0), pink)
    arm = arms[s] = node(body, side+" shoulder", (s*.344, .13, .005))
    ball(arm, white, (0, -.152, 0), (.135, .255, .145))
    ball(arm, blue, (0, -.09, 0), (.139, .067, .15))
    ball(arm, royal, (0, -.294, 0), (.143, .07, .15))
    ball(arm, gold, (0, -.325, 0), (.143, .046, .15))
    ball(arm, sky, (0, -.413, 0), (.15, .166, .155), name="Mitten")
    ball(arm, sky, (-s*.112, -.39, .069), (.07, .087, .072))
    leg = legs[s] = node(body, side+" hip", (s*.186, -.218, .025))
    ball(leg, white, (0, -.102, 0), (.155, .204, .165))
    ball(leg, royal, (0, -.205, .042), (.17, .116, .199))
    ball(leg, blue, (0, -.271, .071), (.186, .145, .22))
    ball(leg, sky, (0, -.334, .092), (.18, .097, .209))
    ball(leg, silver, (0, -.364, .109), (.12, .034, .177))
sparkle(head, (-.47, .637, .237), .093)


# Props share a local origin. Inactive props collapse into the torso, avoiding
# zero-scale matrices in glTF renderers that invert transforms for normals.
props = [node(body, name, scale=(.0001,)*3)
         for name in ("Bubbles", "Hello", "Cookie", "Stretch", "Melody", "Good night")]
for j in range(3):
    r = .034 + j*.018
    ball(props[0], sky, (.076*j, .117*j, 0), r)
    ball(props[0], white, (.076*j-r*.29, .117*j+r*.36, r*.86), r*.18)
for s in (-1, 1):
    ball(props[1], red, (s*.038, 0, 0), (.063, .105, .06), -s*40)
ball(props[2], brown, zero, (.18, .18, .064))
ball(props[2], gold, (0, .013, .022), (.17, .17, .065))
for x, y in [(-.08, .09), (.055, .1), (.11, -.015), (-.089, -.046), (.017, -.083), (-.004, .023)]:
    ball(props[2], brown, (x, y, .073), .026)
sparkle(props[3], zero, .103)
sparkle(props[3], (.136, -.111, 0), .056, mint)
for x in (-.081, .081):
    ball(props[4], mint, (x, .17*x, 0), (.056, .045, .039), 17)
    ball(props[4], mint, (x+.037, .1+.17*x, 0), (.018, .115, .018))
ball(props[4], mint, (.037, .193, 0), (.099, .027, .025), 10)
for j in range(2):
    z = node(props[5], "Zzz", (j*.134, j*.145, 0), scale=(1+j*.35,)*3)
    ball(z, sky, zero, (.072, .018, .018), 48)
    for s in (-1, 1):
        ball(z, sky, (0, s*.047, 0), (.059, .017, .018))


def pose(clip, t):
    # One periodic phase per clip. Limbs are local to the torso, eyes to the head.
    transforms = {}
    a = tau*t
    up, wave, beat = sin(a), cos(a), sin(2*a)
    breath = (1 - cos(2*a)) / 2
    blink = 1 - .96*max(0, cos(a-.9))**185
    head_angle = (0, wave*6, up*4)
    body_angle = (0, 0, 0)
    position = (0, -.37 + .028*breath, 0)
    mouth_size = (1, .83+.24*breath, 1)
    prop_angle = (0, 0, up*12)
    prop_size = 1
    for s in (-1, 1):
        arm = (-14, 0, s*19)
        leg = (-14 + s*5*wave, 0, s*9)
        if clip == 0:
            nod = ((1-wave)/2)**2
            head_angle = (6 + 21*nod, -9, 7 + 7*nod)
            body_angle = (8+6*nod, 0, -6)
            blink = .108 + .48*(1-nod)**11
            mouth_size = (.57, 1.04+nod*.38, 1)
            arm = (-20+beat*5, 0, s*(16+up*6))
            leg = (-48+6*up, 0, s*21)
            prop_at = (.704, .753+.071*up, .1)
            prop_size = .8+.2*wave
        elif clip == 1:
            head_angle = (2*beat, 8*up, 7+beat*3)
            body_angle = (0, -9+5*wave, 6)
            position = (.02*wave, -.37+.049*breath, 0)
            arm = (-25, 0, 112+23*sin(3*a)) if s == 1 else (-9, 0, -38-9*beat)
            leg = (-23+s*15*beat, 0, s*14)
            mouth_size = (1.23, 1.38+.22*wave, 1)
            prop_at = (-.88, .88+.06*beat, .18)
            prop_size = 1+.13*beat
        elif clip == 2:
            bite = .5-.5*wave
            head_angle = (4+9*bite, 3*beat, -3*wave)
            blink *= 1 - .94*bite**16
            arm = (-63, 0, s*(-66-61*bite))
            leg = (-42+7*s*beat, 0, s*25)
            mouth_size = (.78, .6+1.18*bite+.26*sin(6*a), 1)
            prop_at = (0, .081+.233*bite, .552)
            prop_angle = (-12*bite, 0, 9*up)
        elif clip == 3:
            stretch = .5-.5*wave
            head_angle = (-5-9*stretch, 6*up, -8*up)
            body_angle = (-5*stretch, 0, 10*up)
            blink *= 1 - .94*stretch**5
            position = (0, -.37+.063*stretch, 0)
            arm = (-9, 0, s*(86+45*stretch)+9*up)
            leg = (6+10*s*up, 0, s*(22-11*stretch))
            mouth_size = (.87, 1+stretch, 1)
            prop_at = (.835, 1.02+.05*wave, .1)
            prop_size = .62+.52*stretch
            transforms[arms[s], "scale"] = (1, 1+.21*stretch, 1)
        elif clip == 4:
            head_angle = (5*beat, 13*up, 9*wave)
            body_angle = (4*beat, 12*wave, -12*up)
            position = (.089*up, -.37+.09*breath, 0)
            arm = (-37-23*s*up, 0, s*68+46*up)
            leg = (-15-36*max(0, s*up), s*9, s*15+22*wave)
            mouth_size = (1.24, 1.29+.36*beat, 1)
            prop_at = (-.906, .844+.075*beat, .04)
            prop_angle = (0, 0, -12+14*up)
        else:
            head_angle = (8+up*3, 9, -18+3*up)
            body_angle = (8, 4, -9)
            arm = (-53+3*up, 0, 162) if s == 1 else (-39, 0, 12+6*up)
            leg = (-61+3*wave, 0, s*13+12)
            blink = .112
            mouth_size = (.79, .4+.29*wave, 1)
            prop_at = (-.85, .846+.072*up, .17)
            prop_size = .88+.12*wave
        transforms[arms[s], "rotation"] = quat(*arm)
        transforms[legs[s], "rotation"] = quat(*leg)
        blink = max(.115, blink)
        transforms[eyes[s], "scale"] = (1, blink, .46+.54*blink)
        transforms[glints[s], "scale"] = (min(1., blink*1.72),)*3
    transforms[body, "translation"] = position
    transforms[body, "rotation"] = quat(*body_angle)
    transforms[body, "scale"] = (1+.015*breath, 1+.018*breath, 1+.025*breath)
    transforms[head, "rotation"] = quat(*head_angle)
    transforms[mouth, "scale"] = mouth_size
    for i, prop in enumerate(props):
        transforms[prop, "translation"] = prop_at if i == clip else zero
        transforms[prop, "rotation"] = quat(*prop_angle) if i == clip else quat()
        transforms[prop, "scale"] = (prop_size if i == clip else .0001,)*3
    return transforms


def matrix(q, scale):
    x, y, z, w = q
    rotation = ((1-2*(y*y+z*z), 2*(x*y-w*z), 2*(x*z+w*y)),
                (2*(x*y+w*z), 1-2*(x*x+z*z), 2*(y*z-w*x)),
                (2*(x*z-w*y), 2*(y*z+w*x), 1-2*(x*x+y*y)))
    return tuple(tuple(a*b for a, b in zip(row, scale)) for row in rotation)


def world_shapes(frame):
    matrices, origins = [], []
    for i, obj in enumerate(nodes):
        parent = parents[i]
        p = frame.get((i, "translation"), obj["translation"])
        m = matrix(frame.get((i, "rotation"), obj["rotation"]), frame.get((i, "scale"), obj["scale"]))
        if parent is not None:
            pm = matrices[parent]
            p = tuple(b+sum(x*y for x, y in zip(row, p)) for row, b in zip(pm, origins[parent]))
            m = tuple(tuple(sum(x*y for x, y in zip(row, col)) for col in zip(*m)) for row in pm)
        matrices.append(m)
        origins.append(p)
        if "mesh" in obj:
            yield obj["mesh"], p, m


def fit(frames):
    # Exact axis extents of the transformed ellipsoids, including nested rotations.
    lo, hi = [10., 10.], [-10., -10.]
    for frame in frames:
        for _, p, m in world_shapes(frame):
            for axis in range(2):
                r = sqrt(sum(x*x for x in m[axis]))
                lo[axis] = min(lo[axis], p[axis]-r)
                hi[axis] = max(hi[axis], p[axis]+r)
    scale = min(2.22/(hi[0]-lo[0]), 1.92/(hi[1]-lo[1]))
    offset = tuple(-.5*(a+b)*scale for a, b in zip(lo, hi)) + (0,)
    return offset, (scale,)*3


clips = dict(dawn=5.4, morning=3.6, lunch=4.2, afternoon=5.1, evening=3.2, night=6.0)


def animate(index, name, duration):
    count = 96
    frames = [pose(index, j/count) for j in range(count)]
    for frame in frames:
        frame[root, "translation"] = zero
        frame[root, "scale"] = one
        for arm in arms.values():
            frame.setdefault((arm, "scale"), one)
    origin, scale = fit(frames)
    for frame in frames:
        frame[root, "translation"] = origin
        frame[root, "scale"] = scale
    frames.append(frames[0])
    anim = dict(name=name, channels=[], samplers=[])
    G["animations"].append(anim)
    times = accessor([(j*duration/count,) for j in range(count+1)], "SCALAR")
    for i, path in frames[0]:
        values = [f[i, path] for f in frames]
        if index == 1:
            nodes[i][path] = values[0]
        if path == "rotation":
            assert all(abs(sum(a*a for a in q)-1) < 1e-6 for q in values)
        output = accessor(values, "VEC4" if path == "rotation" else "VEC3")
        anim["channels"].append(dict(sampler=len(anim["samplers"]), target=dict(node=i, path=path)))
        anim["samplers"].append(dict(input=times, output=output, interpolation="LINEAR"))
    print(name, duration, "seconds, scale", round(scale[0], 3))
    return frames


def export():
    for i, (name, duration) in enumerate(clips.items()):
        animate(i, name, duration)
    data.extend(bytes(-len(data) % 4))
    G["buffers"] = [dict(byteLength=len(data))]
    info = json.dumps(G, separators=(",", ":")).encode()
    info += b" " * (-len(info) % 4)
    header = struct.pack("<4sIII4s", b"glTF", 2, 28+len(info)+len(data), len(info), b"JSON")
    OUT.parent.mkdir(exist_ok=True, parents=True)
    OUT.write_bytes(header + info + struct.pack("<I4s", len(data), b"BIN\0") + data)
    print(len(nodes), "nodes,", OUT.stat().st_size, "bytes")


if __name__ == "__main__":
    export()
