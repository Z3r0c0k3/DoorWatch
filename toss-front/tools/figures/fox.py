"""Build the original little red fox 'Gureum' for Front Console. Python 3.10+, no third-party modules."""
from collections import defaultdict
import json
from math import sin, cos, pi, sqrt, radians
from pathlib import Path
import struct

TAU = 2*pi
ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / 'apps/android/app/src/main/assets/figures/fox.glb'
doc = dict(asset=dict(version="2.0", generator="Front Console / Gureum"), scene=0,
           scenes=[dict(nodes=[0])], nodes=[], meshes=[], materials=[],
           animations=[], bufferViews=[], accessors=[])
binary = bytearray()
xyz = {}
parts = defaultdict(lambda: defaultdict(lambda: [[], []]))
mats = {}


def mat(name, rgb, roughness=.73):
    mats[name] = len(doc['materials'])
    def linear(c):
        v = c/255
        return v/12.92 if v <= .04045 else ((v+.055)/1.055)**2.4
    doc["materials"].append(dict(name=name, pbrMetallicRoughness=dict(
        baseColorFactor=[linear(c) for c in bytes.fromhex(rgb)] + [1],
        metallicFactor=0, roughnessFactor=roughness)))


for name, rgb in dict(fur="ff8a32", ginger="de5626", honey="ffb34d", vanilla="fff3d9",
                      pink="ff8372", blush="ff9782", mocha="743726", velvet="3e2027",
                      teal="1dbcaf", deep="0f908f", cream="ffdfa0", tongue="fe657d").items():
    mat(name, rgb)
mat('ink', '231520', .25)
mat('iris', '844222', .36)
mat('white', 'ffffff', .22)
mat('gold', 'ffc233', .35)


def node(name, parent=None, pos=(0., 0., 0.)):
    index = len(doc['nodes'])
    xyz[index] = pos
    doc['nodes'].append(dict(name=name, translation=list(pos)))
    if parent is not None:
        doc['nodes'][parent].setdefault('children', []).append(index)
    return index


def sub(a, b):
    return tuple(x-y for x, y in zip(a, b))


def cross(a, b):
    return (a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0])


def unit(a):
    n = sqrt(sum(x*x for x in a))
    assert n > 1e-12
    return tuple(x/n for x in a)


def emit(part, material, vertices, triangles):
    v, t = parts[part][material]
    base = len(v)
    v.extend(vertices)
    t.extend(tuple(base+i for i in face) for face in triangles)


def shell(part, material, sample, bands=16, slices=24):
    # Rings running from the lower to the upper pole. Longitude increases +X to +Z.
    v = [sample(0, 0)]
    for i in range(1, bands):
        for j in range(slices):
            v.append(sample(i/bands, j*TAU/slices))
    top = len(v)
    v.append(sample(1, 0))
    tri = []
    for j in range(slices):
        a, b = 1+j, 1+(j+1)%slices
        tri.append((0, a, b))
        for _ in range(bands-2):
            c, d = a+slices, b+slices
            tri.extend(((a, c, b), (b, c, d)))
            a, b = c, d
        tri.append((a, top, b))
    emit(part, material, v, tri)


def ball(part, material, pos, radius, tilt=0, taper=0, detail=12):
    x, y, z = pos
    rx, ry, rz = radius
    c, s = cos(radians(tilt)), sin(radians(tilt))
    def sample(t, a):
        p = -cos(t*pi)
        r = sin(t*pi)*(1-taper*p)
        u, v = rx*r*cos(a), ry*p
        return (x+c*u-s*v, y+s*u+c*v, z+rz*r*sin(a))
    shell(part, material, sample, detail, detail*2)


def arc(part, material, a, b, c, r, n=10):
    # A rounded quadratic stroke, with its cross-section perpendicular to the tangent.
    v, f = [], []
    for i in range(n+1):
        t = i/n
        x, y, z = (u*(1-t)**2+2*w*t*(1-t)+k*t*t for u,w,k in zip(a,b,c))
        dx, dy, _ = unit(tuple((w-u)*(1-t)+(k-w)*t for u,w,k in zip(a,b,c)))
        for j in range(10):
            th = TAU*j/10
            v.append((x-r*dy*cos(th), y+r*dx*cos(th), z+r*sin(th)))
            if i:
                m, l = (i-1)*10+j, (i-1)*10+(j+1)%10
                f.extend(((m, l, m+10), (l, l+10, m+10)))
    emit(part, material, v, f)
    for p in (a, c):
        ball(part, material, p, (r, r, r), detail=6)


root = node('Gureum')
body = node('Bounce', root, (0,-.46,0))
head = node('Head', body, (0,.435,.015))
tail = node('Brush', body, (.17,-.16,-.235))
eyes = node('Gaze', head, (0,.302,.417))
lashes = node('Blink', head, (0,.302,.463))
mouth = node('Smile', head, (0,.119,.545))
ears, arms, paws, legs = {}, {}, {}, {}

# Cream bib, tucked fox haunches, bright knitted neckerchief with a golden stud.
ball(body,'fur',(0,0,0),(.375,.404,.308),taper=.14,detail=21)
ball(body,'vanilla',(0,-.058,.205),(.251,.281,.119),taper=.17,detail=18)
ball(body,'deep',(0,.222,.008),(.368,.117,.312),-4)
ball(body,'teal',(0,.249,.029),(.387,.12,.326),4,detail=18)
ball(body,'teal',(-.268,.081,.311),(.077,.169,.045),-28,.09)
ball(body,'deep',(-.17,.094,.314),(.064,.142,.039),7)
ball(body,'teal',(-.207,.211,.326),(.112,.091,.071))
ball(body,'gold',(-.202,.211,.39),(.054,.053,.021))
ball(body,'vanilla',(-.217,.232,.406),(.013,.011,.006),detail=7)


# A broad curved brush, tapered to a flicked tip. The two colors share a seam.
def brush(t, angle):
    beta = -.84+2.32*t
    cx = .46*(sin(beta)+sin(.84)) + .092*t**6
    cy = .57*(cos(.84)-cos(beta))+.119*t
    cz = -.13*t
    r = .238*sin(pi*t)**.65*(.7+.59*t)
    dx = 1.0672*cos(beta)+.552*t**5
    dy = 1.3224*sin(beta)+.119
    norm = sqrt(dx*dx+dy*dy)
    return (cx+r*dy*cos(angle)/norm,cy-r*dx*cos(angle)/norm,cz+r*.85*sin(angle))


def tail_mesh():
    count = 32
    # Keep a single continuous skin under the jagged ivory tip.
    for color, start, end in [('fur',0,19), ('vanilla',19,31)]:
        v, f = [], []
        for i in range(start,end+1):
            for j in range(count):
                angle = TAU*j/count
                t = (i + 1.3*cos(5*angle)*max(0,1-abs(i-19)/3))/31
                v.append(brush(t,angle))
                if i>start:
                    a = (i-1-start)*count+j
                    b = (i-1-start)*count+(j+1)%count
                    if i != 1: f.append((a,a+count,b))
                    if i != 31: f.append((b,a+count,b+count))
        emit(tail,color,v,f)


tail_mesh()
# Broad head with a gently narrowing forehead.
ball(head,'fur',(0,.327,0),(.652,.472,.47),taper=.14,detail=29)
ball(head,'fur',(-.074,.763,.055),(.062,.108,.048),47,.48)
ball(head,'fur',(.001,.765,.065),(.047,.083,.048),29,.51)
for side, tag in [(-1, 'L'),(1,'R')]:
    def pt(x,y,z): return (side*x,y,z)
    ear = ears[side] = node('Ear.'+tag, head, pt(.388,.554,-.062))
    # Plump triangular ears with recessed coral pink centers.
    ball(ear,'ginger',pt(.058,.111,0),(.205,.303,.139),-side*24,.5,19)
    ball(ear,'fur',pt(.049,.093,.035),(.196,.299,.138),-side*24,.5,19)
    ball(ear,'pink',pt(.067,.133,.098),(.123,.205,.095),-side*24,.51,18)
    ball(ear,'cream',pt(.028,.049,.155),(.087,.089,.034),-side*29,.43)
    # Two tufts at either cheek flow into a split cream mask.
    ball(head,'fur',pt(.54,.226,.024),(.094,.158,.109),-side*65,.43)
    ball(head,'fur',pt(.489,.135,.017),(.088,.136,.09),-side*85,.48)
    ball(head,'vanilla',pt(.29,.125,.25),(.322,.151,.175),side*13,-.19,20)
    ball(head,'vanilla',pt(.119,.119,.389),(.207,.135,.129),side*6,detail=18)
    ball(head,'blush',pt(.413,.22,.383),(.09,.043,.021),side*9,detail=13)
    for j in (-1,1):
        ball(head,'pink',pt(.415+j*.021,.219+j*.003,.405),(.006,.018,.004),-25,detail=7)
    # Glossy pupils, chestnut irises, twin catchlights and short cream brows.
    ball(eyes,'velvet',pt(.248,0,0),(.093,.115,.064),side*5,detail=17)
    ball(eyes,'iris',pt(.246,-.016,.014),(.084,.095,.058),detail=16)
    ball(eyes,'ink',pt(.243,.009,.023),(.076,.087,.057),detail=16)
    ball(eyes,'white',(side*.245-.029,.047,.075),(.032,.034,.014),detail=10)
    ball(eyes,'white',(side*.245+.036,-.022,.077),(.014,.014,.007),detail=8)
    ball(head,'cream',pt(.247,.475,.406),(.065,.025,.021),-side*10,detail=11)
    arc(lashes,'velvet',pt(.17,.002,0),pt(.246,-.057,.011),pt(.326,.006,0),.014)
    arc(head,'velvet',pt(0,.142,.55),pt(.048,.078,.552),pt(.103,.135,.539),.011)
    for j in range(3):
        ball(head,'cream',pt(.15+j*.021,.133+.021*(j%2),.517-j*.002),(.008,.008,.005),detail=6)

    # Articulated arms, mittens and paws. Local -Y is the resting arm direction.
    arm = arms[side] = node('Shoulder.'+tag,body,pt(.29,.127,.091))
    paw = paws[side] = node('Paw.'+tag,arm,(0,-.308,.055))
    ball(arm,'fur',(0,-.122,.022),(.113,.206,.114),taper=.05)
    ball(paw,'mocha',(0,-.014,0),(.112,.13,.111),taper=.16)
    ball(paw,'pink',(0,-.015,.108),(.048,.043,.009),detail=10)
    for j in (-1,0,1):
        ball(paw,'pink',(j*.046,-.081+abs(j)*.013,.087),(.016,.017,.013),detail=7)
    leg = legs[side] = node('Foot.'+tag,body,pt(.184,-.241,.012))
    ball(leg,'ginger',(0,-.045,.01),(.163,.165,.155))
    ball(leg,'mocha',(0,-.153,.054),(.154,.102,.196),detail=16)
    ball(leg,'vanilla',(0,-.159,.159),(.143,.082,.125),detail=15)
    for j in (-1,0,1):
        ball(leg,'vanilla',(j*.065,-.184,.225-abs(j)*.014),(.058,.052,.068),detail=10)

ball(head,'vanilla',(0,.196,.442),(.174,.117,.105),detail=17)
ball(head,'ink',(0,.195,.535),(.084,.055,.046),taper=-.3,detail=16)
ball(head,'white',(-.023,.217,.574),(.021,.009,.006),detail=8)
ball(mouth,'velvet',(0,-.032,-.018),(.069,.055,.014),taper=-.18)
ball(mouth,'tongue',(0,-.062,-.006),(.043,.023,.008),detail=10)

def quat(x=0,y=0,z=0):
    x,y,z = map(lambda a:radians(a)/2, (x,y,z))
    sx,cx,sy,cy,sz,cz = sin(x),cos(x),sin(y),cos(y),sin(z),cos(z)
    return (sx*cy*cz-cx*sy*sz, cx*sy*cz+sx*cy*sz, cx*cy*sz-sx*sy*cz, cx*cy*cz+sx*sy*sz)


def pose(name, t):
    """Angles in degrees. Each clip writes all animated transforms, including rests."""
    a = t*TAU
    wave = sin(a)
    breath = sin(a*2-.7)
    blink = max(.015, 1-max(0,cos(a-1.6))**140)
    open_eye = blink
    grin = .36+.04*breath
    step = 0.
    x = 0.
    up = .009*breath
    tilt = 0.
    pitch,yaw,roll = 0.,0.,0.
    arms_x = [-14.,-14.]
    spread = [12.,12.]
    wrists = [0.,0.]
    tail_z = 0.
    if name == 'dawn':
        nod = (.5-.5*cos(a))**2
        pitch, yaw, roll = 4+26*nod, -8*wave, -8+5*wave
        tilt = 3*wave
        up -= .053*nod
        arms_x = [-44,-21]
        spread = [-25,8]
        open_eye *= .04+.55*(1-nod)**4
        grin = .18+.77*nod
        tail_z = -7+3*wave
    elif name == 'morning':
        pitch,yaw,roll = -7+2*breath, -8+6*wave, 7+2*breath
        x = .025*wave
        up += .016*(1+sin(3*a))
        tilt = 4+2*wave
        arms_x = [-9,-20+5*breath]
        spread = [23+5*breath,124+14*sin(4*a)]
        wrists = [0,27*sin(4*a-.6)]
        grin = .93+.07*breath
        tail_z = 6+6*sin(3*a)
    elif name == 'lunch':
        pitch, yaw, roll = 8+3*breath, 9*wave, -4+4*wave
        arms_x = [-59+7*breath,-58-7*breath]
        spread = [-24-11*sin(3*a),-24+11*sin(3*a)]
        wrists = [16*sin(3*a),-16*sin(3*a)]
        open_eye *= .85+.15*cos(3*a)
        grin = .58+.42*sin(5*a)
        tail_z = 5*wave
    elif name == 'afternoon':
        lift = .5-.5*cos(a)
        pitch, yaw, roll = 7-22*lift, 5*wave, -7*wave
        tilt = 6*wave
        up += .057*lift
        arms_x = [-27+24*lift,-19+17*lift]
        spread = [20+109*lift+6*wave,18+110*lift-6*wave]
        wrists = [17*lift,17*lift]
        open_eye *= max(.02, 1-1.6*lift)
        grin = .16+.85*lift
        tail_z = -4+14*lift
    elif name == 'evening':
        step = sin(2*a)
        x = .067*step
        up += .041*abs(step)**2
        tilt = -8*step
        pitch,yaw,roll = -4+3*cos(4*a),-11*step,6*step
        spread = [57+39*step,57-39*step]
        arms_x = [-24+12*step,-24-12*step]
        wrists = [22*cos(2*a),-22*cos(2*a)]
        grin = .86+.11*sin(4*a)
        tail_z = 10*step
    elif name == 'night':
        pitch, yaw, roll = 9+2*wave, -11+3*wave, 15+2*wave
        tilt = 6
        up -= .034
        x = -.034
        arms_x = [-108+2*wave,-64+2*wave]
        spread = [5,-35]
        wrists = [-18,6]
        open_eye = .01
        grin = .08
        tail_z = -11+2*wave

    out = {(body,'translation'):(x,xyz[body][1]+up,0),
           (body,'rotation'):quat(0,3*wave,tilt),
           (body,'scale'):(1-.009*breath,1+.014*breath,1+.012*breath),
           (head,'rotation'):quat(pitch,yaw,roll),
           (tail,'rotation'):quat(3*breath,6*wave,tail_z+3*breath),
           (eyes,'scale'):(1.,max(.01,open_eye),1.) if open_eye>.17 else (.01,.01,.01),
           (lashes,'scale'):(1.,1.,1.) if open_eye<=.17 else (.01,.01,.01),
           (mouth,'scale'):(max(.15,grin**.45),grin,1.)}
    for j, s in enumerate((-1,1)):
        flick = max(0,cos(a-1.8*s))**18
        out[ears[s],'rotation'] = quat(4*breath,0,-s*(1.8*wave+10*flick))
        out[arms[s],'rotation'] = quat(arms_x[j],0,s*spread[j])
        reach = 1.
        if name == 'morning' and s == 1:
            reach = 1.16+.035*sin(4*a)
        elif name == 'afternoon':
            reach = 1+.26*lift
        elif name == 'evening':
            reach = 1+.08*abs(step)
        out[arms[s],'scale'] = (1.,reach,1.)
        out[paws[s],'rotation'] = quat(4*wave,0,s*wrists[j])
        out[legs[s],'rotation'] = quat(-6-28*max(0,s*step),0,s*(4+10*max(0,s*step)))
        px, py, pz = xyz[legs[s]]
        out[legs[s],'translation'] = (px, py+.067*max(0,s*step), pz)
    return out


def accessor(data, kind, indices=False):
    packed = [v for row in data for v in row]
    size = len(packed)
    offset = len(binary)
    fmt = '<'+str(size)+('H' if indices else 'f')
    binary.extend(struct.pack(fmt,*packed))
    length = len(binary)-offset
    binary.extend(bytes(-len(binary)%4))
    doc['bufferViews'].append(dict(buffer=0,byteOffset=offset,byteLength=length))
    width = len(data[0])
    stored = struct.unpack_from(fmt,binary,offset)
    ranges = [stored[k::width] for k in range(width)]
    doc['accessors'].append(dict(bufferView=len(doc['bufferViews'])-1,componentType=5123 if indices else 5126,
        count=len(data),type=kind,min=list(map(min,ranges)),max=list(map(max,ranges))))
    return len(doc['accessors'])-1


def build_meshes():
    for part, batches in parts.items():
        target = doc['nodes'][part]
        target['mesh'] = len(doc['meshes'])
        primitives = []
        for color,(v,f) in batches.items():
            # Discard any unused duplicate pole vertices at the tail endpoints.
            ids = sorted({i for face in f for i in face})
            mapping = {k:j for j,k in enumerate(ids)}
            v = [v[k] for k in ids]
            f = [tuple(mapping[k] for k in face) for face in f]
            norms = [[0.,0.,0.] for _ in v]
            for i,j,k in f:
                normal = cross(sub(v[j],v[i]),sub(v[k],v[i]))
                for p in (i,j,k):
                    for axis in range(3): norms[p][axis] += normal[axis]
            normals = [unit(n) for n in norms]
            pos, nor = accessor(v,'VEC3'), accessor(normals,'VEC3')
            idx = accessor([(i,) for face in f for i in face],'SCALAR',True)
            primitives.append(dict(attributes=dict(POSITION=pos,NORMAL=nor),indices=idx,material=mats[color]))
        doc['meshes'].append(dict(name=target['name'],primitives=primitives))


def animations():
    for name,duration in [('dawn',5.4),('morning',3.6),('lunch',4.2),('afternoon',5.),('evening',3.2),('night',6.2)]:
        steps = round(duration*24)
        frames = [pose(name,i/steps) for i in range(steps)]
        frames.append(frames[0])
        times = accessor([(i*duration/steps,) for i in range(steps+1)],'SCALAR')
        channels, samplers = [], []
        for part,path in frames[0]:
            values = [frame[part,path] for frame in frames]
            dest = accessor(values,'VEC4' if path=='rotation' else 'VEC3')
            channels.append(dict(sampler=len(samplers),target=dict(node=part,path=path)))
            samplers.append(dict(input=times,output=dest,interpolation='LINEAR'))
        doc['animations'].append(dict(name=name,channels=channels,samplers=samplers))


def world_matrices(frame):
    result = {}
    def visit(i, parents):
        x,y,z,w = frame.get((i,'rotation'),(0,0,0,1))
        s = frame.get((i,'scale'),doc['nodes'][i].get('scale',(1,1,1)))
        p = frame.get((i,'translation'),doc['nodes'][i]['translation'])
        rotation = ((1-2*y*y-2*z*z,2*x*y-2*z*w,2*x*z+2*y*w),
                    (2*x*y+2*z*w,1-2*x*x-2*z*z,2*y*z-2*x*w),
                    (2*x*z-2*y*w,2*y*z+2*x*w,1-2*x*x-2*y*y))
        rows = [tuple(r[j]*s[j] for j in range(3))+(p[k],) for k,r in enumerate(rotation)]
        if parents:
            columns = list(zip(*(rows+[(0,0,0,1)])))
            rows = [tuple(sum(a*b for a,b in zip(r,c)) for c in columns) for r in parents]
        result[i] = rows
        for kid in doc['nodes'][i].get('children',[]): visit(kid, rows)
    visit(root,None)
    return result


def measure():
    # Bound sampled silhouettes, including intermediate motion, with a small safety margin.
    points = {i:[p for vs,_ in groups.values() for p in vs[::5]] for i,groups in parts.items()}
    loX,loY,hiX,hiY = 1.,1.,-1.,-1.
    for clip in doc['animations']:
        for k in range(48):
            transforms = world_matrices(pose(clip['name'],k/48))
            for i,v in points.items():
                (a,b,c,d),(e,f,g,h),_ = transforms[i]
                xs = [x*a+y*b+z*c+d for x,y,z in v]
                ys = [x*e+y*f+z*g+h for x,y,z in v]
                loX,hiX = min(loX,min(xs)),max(hiX,max(xs))
                loY,hiY = min(loY,min(ys)),max(hiY,max(ys))
    return loX,loY,hiX,hiY


def save():
    build_meshes()
    animations()
    for (part, prop), value in pose('morning',0).items():
        doc['nodes'][part][prop] = list(value)
    x0,y0,x1,y1 = measure()
    scale = min(2.265/(x1-x0),1.968/(y1-y0))
    doc['nodes'][root].update(scale=[scale]*3,translation=[-scale*(x0+x1)/2,-scale*(y0+y1)/2,0])
    print('Motion envelope:',measure())
    doc['buffers'] = [dict(byteLength=len(binary))]
    meta = json.dumps(doc,separators=(',',':')).encode('utf8')
    meta += b' '*(-len(meta)%4)
    payload = struct.pack('<4sII',b'glTF',2,28+len(meta)+len(binary))
    payload += struct.pack('<I4s',len(meta),b'JSON')+meta
    payload += struct.pack('<I4s',len(binary),b'BIN\0')+binary
    OUTPUT.parent.mkdir(exist_ok=True,parents=True)
    OUTPUT.write_bytes(payload)
    print(OUTPUT, len(payload),'bytes', len(doc['meshes']),'meshes',len(doc['animations']),'clips')


if __name__ == '__main__':
    save()
