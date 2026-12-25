"""Retarget the supplied LD figure to six idle loops and four touch reactions.

Run from the repository root with the original exported GLB next to README.md.
The original vertex attributes, embedded textures and source credits are preserved.
"""
import json
import struct
from math import cos, sin, tau
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation
from ellen_blink import blink_delta

root = Path(__file__).resolve().parents[2]
source = root / 'ellen_joe_v3_maid_zzz_sfm.glb'
destination = root / 'apps/android/app/src/main/assets/figures/ellen.glb'
blob = source.read_bytes()
size = struct.unpack_from('<I', blob, 12)[0]
g = json.loads(blob[20:20+size])
binary = bytearray(blob[28+size:])
nodes, meshes, skin = g['nodes'], g['meshes'], g['skins'][0]
assert len(nodes) == 276 and nodes[13]['name'] == 'bip_head_011'
assert len(skin['joints']) == 263 and nodes[217]['name'].startswith('Skn_Tail_00')

def read(index):
    a = g['accessors'][index]
    v = g['bufferViews'][a['bufferView']]
    dtype = np.dtype({5123:'<u2', 5126:'<f4'}[a['componentType']])
    k = {'VEC3':3, 'VEC4':4, 'MAT4':16}[a['type']]
    return np.ndarray((a['count'], k), dtype, binary, v.get('byteOffset', 0) + a.get('byteOffset', 0),
                      strides=(v.get('byteStride', k*dtype.itemsize), dtype.itemsize))

def write(floats, kind, bounds=False):
    data = np.asarray(floats, dtype='<f4')
    assert np.isfinite(data).all()
    binary.extend(bytes(-len(binary) % 4))
    view = dict(buffer=0, byteLength=data.nbytes, byteOffset=len(binary))
    g['bufferViews'].append(view)
    binary.extend(data.tobytes())
    a = dict(bufferView=len(g['bufferViews'])-1, componentType=5126, type=kind, count=len(data))
    if bounds:
        values = data.reshape(len(data), -1)
        a.update(min=values.min(0).tolist(), max=values.max(0).tolist())
    g['accessors'].append(a)
    return len(g['accessors'])-1

def compact_palette():
    # Keep the entire joint hierarchy for FK. Only weighted joints need a skin slot.
    weighted = set()
    attributes = [m['primitives'][0]['attributes'] for m in meshes]
    for a in attributes:
        weighted.update(read(a['JOINTS_0'])[read(a['WEIGHTS_0']) > 0].tolist())
    used = sorted(weighted)
    assert len(used) <= 256
    lookup = np.zeros(len(skin['joints']), dtype=np.uint16)
    lookup[used] = np.arange(len(used))
    for a in attributes:
        read(a['JOINTS_0'])[:] = lookup[read(a['JOINTS_0'])]
    skin['joints'] = [skin['joints'][i] for i in used]
    inverse = read(skin['inverseBindMatrices'])[used].copy()
    skin['inverseBindMatrices'] = write(inverse, 'MAT4')

compact_palette()
# The original SFM eye overlays require engine-specific blending. The textured
# face already has complete sclerae and irises. Do not render the two opaque masks.
for i in (270, 271):
    nodes[i].pop('skin')
    nodes[i].pop('mesh')
face = meshes[0]
prim = face['primitives'][0]
delta = blink_delta(read(prim['attributes']['POSITION']).copy())
prim['targets'] = [{'POSITION':write(delta, 'VEC3', True)}]
face.update(weights=[0.0], extras=dict(targetNames=['Blink']))

# Compute joint frames in GLB world space, including the FBX axis conversions.
parent = {child:i for i, n in enumerate(nodes) for child in n.get('children', [])}
world = []
for i, n in enumerate(nodes):
    local = np.eye(4)
    if 'matrix' in n:
        local = np.array(n['matrix']).reshape(4,4).T
    else:
        rot = Rotation.from_quat(n.get('rotation', [0,0,0,1])).as_matrix()
        local[:3,:3] = rot @ np.diag(n.get('scale', [1,1,1]))
        local[:3,3] = n.get('translation', [0,0,0])
    world.append(world[parent[i]] @ local if i in parent else local)
world = np.asarray(world)
pos = world[:,:3,3]
axes = Rotation.from_matrix(world[:,:3,:3]).as_matrix()
# Keep skinned mesh nodes in identity space, folding the paired FBX unit and
# axis conversions into the armature root. The bind matrices stay unchanged.
for node in nodes[:6]:
    node.pop('matrix',None)
nodes[6]['rotation'] = Rotation.from_matrix(axes[6]).as_quat().tolist()

def direction(v):
    return v / np.linalg.norm(v)

def frame(thumb, length):
    y = direction(np.asarray(length, float))
    z = direction(np.cross(thumb, y))
    return np.column_stack([np.cross(y, z), y, z])

def xyz(pitch=0, yaw=0, tilt=0):
    return Rotation.from_euler('xyz', [pitch, yaw, tilt], degrees=True).as_matrix()

def wave(p, center, width):
    return (0.5 + .5*cos(tau*(p-center))) ** width

def arm(keys, side, wrist, pole, vector, palm, curl):
    # Two-link IK in the upper torso's frame. The pole sets the elbow's
    # preferred side of the bend plane. Preserve both segment lengths.
    s = side
    upper, lower, hand, fix = (85,86,87,111) if s == 1 else (130,135,141,139)
    base = pos[upper]
    a = np.linalg.norm(pos[lower]-base)
    b = np.linalg.norm(pos[hand]-pos[lower])
    aim = direction(wrist-base)
    dist = min(np.linalg.norm(wrist-base), a+b-.03)
    reach = (dist*dist + a*a - b*b)/(2*dist)
    outward = direction(pole - aim*np.dot(aim, pole))
    elbow = base + aim*reach + outward*np.sqrt(max(0, a*a-reach*reach))
    upper_axis = direction(elbow-base)
    lower_axis = direction(base+aim*dist-elbow)
    u = frame(lower_axis, upper_axis) @ axes[upper].T
    f = frame(-upper_axis, lower_axis) @ axes[lower].T
    # Build the palm orientation from the actual knuckle line, not the
    # asymmetric hand bone axes of the source skeleton.
    straight = frame([0,0,1], [s*.68,-.735,0])
    h = frame(np.cross(vector, -s*np.asarray(palm)), vector) @ straight.T
    keys[upper] = u
    keys[lower] = u.T @ f
    keys[hand] = f.T @ h
    keys[fix] = Rotation.from_rotvec(Rotation.from_matrix(f.T @ u).as_rotvec()*.42).as_matrix()
    # Curl from the knuckles, with a lighter bend at the fingertips.
    start = [92,96,100,104] if s == 1 else [150,154,158,142]
    for finger, joint in enumerate(start):
        for segment, weight in enumerate((.65,1,.56)):
            keys[joint+segment] = xyz(-s*curl*(.75+finger*.13)*weight)

def gestures(keys, part, p, breath):
    swing = sin(tau*p)
    beat = sin(tau*p*2)
    for s in (-1, 1):
        def set_arm(wrist, pole, hand, normal, bend):
            arm(keys, s, np.array(wrist), np.array(pole, float), np.array(hand, float), normal, bend)
        # Relaxed hands are kept outside the bell-shaped skirt.
        set_arm([s*(9.1+.24*beat),34.55+.18*breath,2.35+.38*swing],
                [s*.45,-.3,-1], [s*.08,-1,.03], [-s,0,.15], 27+3*breath)
        if part == 'dawn' and s == -1:
            yawn = wave(p,.43,3)
            set_arm([-3.95+1.3*yawn,47.6+2.15*yawn,5.7+.18*beat],
                    [-.4,-1,.08], [.36,.98,-.18], [.22,-.2,-1], 52-10*yawn)
        elif part == 'morning' and s == -1:
            hi = wave(p,.28,2)+wave(p,.79,3)
            turn = sin(tau*p*6)*hi
            set_arm([-10.4+1.25*turn,51.4+.75*hi,4.4+.35*beat],
                    [-.24,-1,-.2], [turn*.49-.12,1,.07], [0,0,1], 9-6*hi)
        elif part == 'lunch':
            # Hands together, with a small expectant lift before lunch.
            lift = 1.2*wave(p,.34,4)+.32*beat
            set_arm([s*1.65,42.5+lift,7.45-.4*breath],
                    [s*.47,-1,-.12], [-s*.36,1,-.27], [-s,0,.1], 19-5*lift)
        elif part == 'afternoon':
            stretch = wave(p,.48,2)
            set_arm([s*(6.7+1.6*stretch),56.2+1.7*stretch,-5.15-.36*beat],
                    [s,0,.22], [-s,.48+.13*beat,.06], [0,0,1], 19+4*beat)
        elif part == 'evening' and s == 1:
            reach = wave(p,.28,3)
            set_arm([13+1.75*reach,43.2+1.45*reach,7.35+.45*swing],
                    [.22,-1,-.55], [1,.28+.13*beat,.42], [-.25,1,.28], 20-10*reach)
        elif part == 'night':
            x = 4.15+.38*breath
            set_arm([x+s*.98,50.6+s*.15+.32*breath,4.9-s*.55],
                    [s*.24,-1,.22], [-.22-s*.145,1,-.28], [-s,-.12,-.35], 9)

REACTIONS = ('hello', 'curious', 'surprise', 'cheer')

def ease(t):
    t = np.clip(t, 0., 1.)
    return t*t*(3-2*t)

def reaction(keys, part, p):
    # A short neutral lead-in and release let every reaction share one resting pose.
    lift = .17 if part == 'surprise' else .235
    def weight(delay=0.):
        return ease((p-.035-delay)/lift) * ease((.955-p-delay)/.24)

    def raise_arm(s, wrist, pole, hand, palm, curls, delay=0.):
        raised = {}
        arm(raised, s, np.array(wrist), np.array(pole, float), np.array(hand, float), palm, 0)
        # In bind space the knuckle line runs along Z, with mirrored flexion.
        fingers = (92,96,100,104) if s == 1 else (150,154,158,142)
        for joint, curl in zip(fingers, curls):
            for segment, bend in enumerate((.82, 1., .6)):
                raised[joint+segment] = xyz(0, 0, -s*curl*bend)
        amount = weight(delay)
        for joint, target in raised.items():
            # Solve the target in torso space, then ease each local joint along
            # its shortest arc. This keeps limb lengths fixed during the lift.
            start = keys[joint]
            angle = Rotation.from_matrix(start.T @ target).as_rotvec()
            keys[joint] = start @ Rotation.from_rotvec(angle*amount).as_matrix()

    if part == 'hello':
        swing = sin(tau*(4*p-.12)) * wave(p,.46,1)
        nod = wave(p,.59,12)
        raise_arm(-1, [-9.65+1.12*swing,52.4+.6*nod,4.8], [-.24,-1,-.2],
                  [.54*swing-.08,1,.07], [0,0,1], (4,5,7,10))
        angles = (9-3*nod, 6, -4+10*nod, 2+3*nod, -7)
        gaze, corner, center = [-.04,.012,0], .075, -.065
    elif part == 'curious':
        look = wave(p,.42,8)
        raise_arm(1, [4.9,49.3+.35*look,4.8], [.4,-1,.05],
                  [-.63,.8,-.27], [-.55,-.5,-.5], (4,58,68,72))
        angles = (-17-6*look, -6-7*look, 4-6*look, 4, 6)
        gaze, corner, center = [.105*look,.075*look,0], .004, -.043
    elif part == 'surprise':
        recoil = wave(p,.23,22)
        settle = wave(p,.63,6)
        for s in (-1,1):
            raise_arm(s, [s*(6.9+.7*recoil),49.25+1.6*recoil-.7*settle,6.25], [s*.4,-1,-.08],
                      [s*.33,1,.08], [0,0,1], (5,7,9,13), .014 if s == 1 else 0)
        angles = (3-7*settle, -4, -4-8*recoil+5*settle, -2-5*recoil, 1)
        gaze, corner, center = [0,-.035,0], -.018+.06*settle, -.11+.06*settle
    else:  # cheer
        pump = wave(p,.345,24)+wave(p,.595,24)
        for s in (-1,1):
            wrist = [-7.9,49.5+4.8*pump,5.3] if s == -1 else [5.5,46.25+.8*pump,6.5]
            raise_arm(s, wrist, [s*.36,-1,-.18], [-s*.17,1,.08],
                      [-s,0,-.5], (82,86,87,85), .035 if s == 1 else 0)
        angles = (6+3*pump, 8, 6-11*pump, 5-4*pump, -8)
        gaze, corner, center = [-.03,.02,0], .074, -.09
    gain = weight()
    return np.array(angles)*gain, np.array(gaze)*gain, corner*gain, center*gain

def pose(part, p):
    k = {}
    a = tau*p
    breath = sin(a*2-.8)
    shift = sin(a)
    nod = wave(p,.46,6)
    glance = wave(p,.74,4)
    arms = {}
    gestures(arms,part,p,breath)
    if part in REACTIONS:
        angles, gaze, smile, center = reaction(arms,part,p)
    else:
        gaze = np.array([.04*sin(2*a)-.084*glance,-.035*nod+.018*breath,0])
        smile = .035 if part in ('morning','evening') else .01
        center = -.052*nod
        angles = {
            'dawn': (8+4*shift, -7+6*glance, 6+14*nod, 3+3*nod, -5),
            'morning': (6+3*shift, 7+3*glance, -3+6*nod, 1, -8),
            'lunch': (-6+3*shift, -5+13*glance, 1+9*nod, 3, 4),
            'afternoon': (6*shift, 5+6*shift, -6-5*nod, -2-2*nod, -3),
            'evening': (-5+4*shift, -9+17*glance, 10*nod, 1+6*nod, 9),
            'night': (-19-2*breath, -3+5*shift, 5+3*nod, 2, 1)
        }[part]
    tilt, yaw, pitch, torso, turn = angles
    # Weight stays on the feet. Distribute breathing and weight shifts up
    # the spine rather than moving the model root through the floor.
    k[9] = xyz(.25*torso,turn*.27+.8*shift,1.4*shift)
    k[10] = xyz(.36*torso-.5*breath,.34*turn,.8*shift)
    k[11] = xyz(.39*torso-.95*breath,.39*turn+.8*shift,-.65*shift)
    k[12] = xyz(.35*pitch,.38*yaw,.36*tilt)
    k[13] = xyz(.65*pitch+.72*breath,.62*yaw,.64*tilt+.8*sin(3*a))
    # A travelling wave, progressively delayed towards the tail fin.
    for i, (base, down) in enumerate(zip([12,13,6,3,-7,-10,-9],[-4,-5,-4,2,5,7,5])):
        k[217+i] = xyz(down+1.6*sin(a*2-i*.49),base+2.2*sin(a-i*.43),1.8*sin(a-i*.28))
    for i, joint in enumerate([26,29,33,36,39,42,46,49,52,54,62,63,56,58,60]):
        k[joint] = xyz(.8*sin(2*a-.2*i),.6*shift,1.35*sin(2*a-.24*i)+.65*shift)
    for i, joint in enumerate([162,167,172,177,182,187,192,213,197,201,205,209,70,77]):
        k[joint] = xyz(.85*sin(a*2-i*.27),-.9*shift,1.1*sin(a-i*.19))
    k.update(arms)
    for joint, motion in k.items():
        # Convert world-axis offsets back into the original local joint frame.
        yield (joint,'rotation'), Rotation.from_matrix(
            axes[parent[joint]].T @ motion @ axes[joint]).as_quat()
    for joint in (15,18):
        yield (joint,'translation'), np.array(nodes[joint]['translation']) + axes[parent[joint]].T @ gaze
    for joint in (20,22,24):
        lip = center if joint == 22 else smile+.012*breath
        yield (joint,'translation'), np.array(nodes[joint]['translation']) + axes[parent[joint]].T @ [0,lip,0]

def clip(part, seconds, blinks):
    anim = dict(name=part, channels=[], samplers=[])
    def channel(joint,path,times,values,kind):
        index = len(anim['samplers'])
        anim['samplers'].append(dict(input=times,output=write(values,kind),interpolation='LINEAR'))
        anim['channels'].append(dict(sampler=index,target=dict(node=joint,path=path)))
    frames = round(seconds*(25 if part in REACTIONS else 10))
    timeline = write(np.linspace(0, seconds, frames+1),'SCALAR',True)
    tracks = {}
    for frame in range(frames+1):
        for target, value in pose(part, frame/frames):
            track = tracks.setdefault(target, [])
            if target[1]=='rotation' and track and np.dot(track[-1],value)<0:
                value = -value
            track.append(value)
    for (joint,path), track in tracks.items():
        assert np.allclose(track[0],track[-1],atol=1e-5), (part,joint)
        channel(joint,path,timeline,track,'VEC4' if path == 'rotation' else 'VEC3')
    times, closed = [0.0], [0.0]
    for at, hold in blinks:
        down = .28 if hold > .4 else .085
        up = .48 if hold > .4 else .145
        times.extend([at-down,at,at+hold,at+hold+up])
        closed.extend([0.,1.,1.,0.])
    times.append(seconds)
    closed.append(0.)
    assert min(np.diff(times)) > 0
    channel(269,'weights',write(times,'SCALAR',True),closed,'SCALAR')
    return anim

g['animations'] = [
    clip('dawn',9,[(1.0,.08),(2.9,2.35),(7.4,.15)]),
    clip('morning',7,[(1.7,.045),(4.8,.06),(5.24,.04)]),
    clip('lunch',8,[(1.1,.055),(3.55,.12),(6.4,.045)]),
    clip('afternoon',9,[(1.9,.05),(3.2,1.8),(7.4,.04)]),
    clip('evening',8,[(.95,.04),(3.52,.24),(6.9,.055)]),
    clip('night',10,[(.8,.09),(2.,5.6),(8.6,.08)]),
    clip('hello',3.2,[(.32,.045),(2.40,.065)]),
    clip('curious',3.2,[(.63,.055),(2.18,.11)]),
    clip('surprise',3.2,[(.29,.045),(1.32,.05),(1.63,.05)]),
    clip('cheer',3.2,[(.37,.05),(1.79,.16)])
]
def add_lining():
    # Close the open costume interior for full vertical orbits. All clips
    # keep the pelvis fixed, so the inset can share the scene's bind space.
    points, normals = [], []
    def rim(angle):
        return (8.0*cos(angle), 32.5, -.55 + 6.08*sin(angle))
    for i in range(48):
        a, b = rim(tau*i/48), rim(tau*(i+1)/48)
        center = np.array([0., 31.15, -.55])
        points.extend((center, a, b))
        normals.extend([direction(np.cross(a-center, b-center))]*3)
    attrs = dict(POSITION=write(points, 'VEC3', True), NORMAL=write(normals, 'VEC3'))
    fabric = dict(baseColorFactor=[.024,.024,.042,1.], metallicFactor=0., roughnessFactor=1.)
    g['materials'].append(dict(name='Lining', doubleSided=True, pbrMetallicRoughness=fabric))
    meshes.append(dict(primitives=[dict(attributes=attrs, material=len(g['materials'])-1)]))
    g['scenes'][g.get('scene', 0)]['nodes'].append(len(nodes))
    nodes.append(dict(name='Lining', mesh=len(meshes)-1))

add_lining()
g['asset']['generator'] = 'Front Console LD rig adapter'
g['buffers'][0]['byteLength'] = len(binary)
header = json.dumps(g, separators=(',',':'), ensure_ascii=False).encode()
header += b' ' * (-len(header)%4)
binary.extend(bytes(-len(binary)%4))
destination.parent.mkdir(parents=True,exist_ok=True)
with destination.open('wb') as out:
    out.write(struct.pack('<4sIII4s', b'glTF',2,len(header)+len(binary)+28,len(header),b'JSON'))
    out.write(header)
    out.write(struct.pack('<I4s',len(binary),b'BIN\0'))
    out.write(binary)
print(destination.name, destination.stat().st_size, 'bytes;', len(skin['joints']), 'weighted joints')
