"""Build the original Dawn survey craft, in metres, as a self-contained glTF 2.0 binary."""
import json
import math
import struct
from pathlib import Path

hull, pearl, gray, dark, black = 'd6e4ec', 'fff5dd', '607389', '243445', '0d192d'
glass, aqua, glow, orange, red = '146d97', '23deff', 'baffff', 'ff762e', 'bd321d'
vertices, indices = [], []


def panel(points, paint):
    a, b, c = points[:3]
    x, y, z = (i-j for i, j in zip(b, a))
    u, v, w = (i-j for i, j in zip(c, a))
    normal = (y*w-z*v, z*u-x*w, x*v-y*u)
    normal = tuple(n/math.hypot(*normal) for n in normal)
    rgb = tuple((channel/255)**2.2 for channel in bytes.fromhex(paint))
    for i in range(2, len(points)):
        indices.extend([len(vertices), len(vertices)+i-1, len(vertices)+i])
    for p in points:
        vertices.append((*p, *normal, *rgb))


def loft(x, sections, sides=12):
    """Cross sections along +Z, with one colour per armour band."""
    last = None
    for z, y, rx, ry, paint in sections:
        ring = [(x+rx*math.cos(t*math.tau/sides), y+ry*math.sin(t*math.tau/sides), z)
                for t in range(sides)]
        if last:
            for i in range(sides):
                panel([last[i-1], last[i], ring[i], ring[i-1]], paint)
        else:
            panel(ring[::-1], paint)
        last = ring
    panel(last, paint)


def plate(side, outline, y, thickness, paint, edge=dark, slope=0):
    # Points ordered counterclockwise in XZ, mirror winding on port.
    bottom = [(side*x, y+x*slope, z) for x, z in outline[::side]]
    top = [(x, h+thickness, z) for x, h, z in bottom]
    panel(top[::-1], paint)
    panel(bottom, edge)
    for i in range(len(top)):
        panel([bottom[i-1], top[i-1], top[i], bottom[i]], edge)


# Central fuselage and stepped cockpit glazing.
loft(0, [(-.70, .02, .095, .075, dark), (-.56, .03, .17, .115, gray),
         (-.35, .03, .205, .138, hull), (.08, .01, .185, .128, pearl),
         (.38, -.01, .122, .09, hull), (.54, -.015, .087, .073, orange),
         (.69, -.025, .024, .023, pearl), (.71, -.025, .013, .012, dark)])
loft(0, [(-.28, .13, .08, .035, dark), (-.10, .139, .121, .102, dark),
         (-.083, .14, .119, .101, aqua), (.074, .131, .114, .090, glass),
         (.09, .13, .115, .09, dark), (.255, .092, .082, .061, glass),
         (.314, .075, .061, .022, dark)])
loft(0, [(-.83, .02, .049, .049, glow), (-.788, .02, .075, .075, aqua),
         (-.76, .02, .09, .09, dark), (-.69, .02, .11, .11, gray)], 16)
for side in (-1, 1):
    # Swept wings, inlaid striping and navigation lights.
    plate(side, [(.09,-.49),(.75,-.57),(.78,-.48),(.51,-.136),(.115,.225)], -.05,.074,hull,gray,.08)
    plate(side, [(.15,-.44),(.71,-.509),(.735,-.466),(.16,.055)], .0245,.004,dark,gray,.08)
    plate(side, [(.43,-.286),(.727,-.518),(.74,-.461),(.43,-.198)], .03,.005,orange,red,.08)
    plate(side, [(.65,-.555),(.77,-.606),(.785,-.464),(.65,-.302)], .009,.052,orange,red,.08)
    plate(side, [(.729,-.477),(.784,-.499),(.784,-.458),(.73,-.395)], .0615,.006,aqua,glow,.08)
    for i in range(3):
        x = .405+i*.046
        plate(side, [(x,-.424),(x+.023,-.43),(x+.05,-.34),(x+.025,-.34)], .031,.007,pearl,hull,.08)
    # Twin turbine nacelles with layered intake rims, glowing cores and exhaust collars.
    x = side*.305
    loft(x, [(-.655,.07,.078,.078,glow),(-.632,.07,.094,.094,aqua),
             (-.625,.07,.099,.099,black),(-.56,.07,.113,.113,gray),
             (-.532,.07,.115,.115,black),(-.505,.07,.116,.116,aqua),
             (-.44,.07,.13,.13,dark),(-.409,.07,.132,.132,orange),
             (-.14,.07,.129,.129,pearl),(-.119,.07,.128,.128,dark),
             (.032,.07,.125,.125,hull),(.068,.07,.122,.122,orange),
             (.083,.07,.109,.109,pearl),(.083,.07,.094,.094,gray),
             (.061,.07,.09,.09,black),(.057,.07,.076,.076,aqua),
             (.043,.07,.064,.064,dark),(.052,.07,.038,.038,black),
             (.087,.07,.012,.012,glow)], 16)
    for i in range(5):
        z = -.38+i*.043
        plate(side, [(.275,z),(.335,z),(.335,z+.017),(.275,z+.017)], .194,.009,dark,gray)
    # Canted stabilizers with high-visibility tips.
    for low, high, paint in [(0,.76,hull),(.76,.82,dark),(.82,1,orange)]:
        fin = [(side*(.295+.13*t),.158+t*.232,-.23-.29*t+offset)
               for t, offset in [(low,-.28),(low,0),(high,0),(high,-.123)]]
        other = [(x+.024*side,y,z) for x,y,z in fin]
        panel(fin[::side],paint)
        panel(other[::-side],paint)
        for i in range(4):
            panel([fin[i-1],other[i-1],other[i],fin[i]], gray)
    # Sensor booms and nose pinstripes.
    loft(side*.152, [(-.084,.017,.042,.04,gray),(.24,.017,.041,.038,orange),
                     (.28,.016,.035,.031,black),(.452,.014,.018,.018,hull),
                     (.47,.014,.016,.016,aqua)], 8)
    plate(side, [(.03,.315),(.056,.31),(.04,.512),(.027,.53)], .058,.008,orange,red)


def build():
    vb = b''.join(struct.pack('<9f', *v) for v in vertices)
    ib = struct.pack(f'<{len(indices)}I', *indices)
    xyz = list(zip(*vertices))[:3]
    doc = dict(asset=dict(version='2.0', generator='Vulkan Studio / Dawn'),
               scene=0, scenes=[dict(nodes=[0])], nodes=[dict(name='Dawn',mesh=0)],
               meshes=[dict(primitives=[dict(attributes=dict(POSITION=0,NORMAL=1,COLOR_0=2),indices=3,mode=4)])],
               buffers=[dict(byteLength=len(vb)+len(ib))],
               bufferViews=[dict(buffer=0,byteOffset=0,byteLength=len(vb),byteStride=36,target=34962),
                            dict(buffer=0,byteOffset=len(vb),byteLength=len(ib),target=34963)],
               accessors=[dict(bufferView=0,byteOffset=i*12,componentType=5126,count=len(vertices),type='VEC3')
                          for i in range(3)] +
                         [dict(bufferView=1,byteOffset=0,componentType=5125,count=len(indices),type='SCALAR')])
    doc['accessors'][0].update(min=list(map(min,xyz)),max=list(map(max,xyz)))
    meta = json.dumps(doc,separators=(',',':')).encode()
    meta += b' ' * (-len(meta)%4)
    return (struct.pack('<4s4I',b'glTF',2,28+len(meta)+len(vb)+len(ib),len(meta),0x4E4F534A)
            + meta + struct.pack('<2I',len(vb)+len(ib),0x004E4942) + vb + ib)


if __name__ == '__main__':
    target = Path(__file__).resolve().parents[1]/'native/OnDevice/glb/assets/dawn.glb'
    target.parent.mkdir(parents=True,exist_ok=True)
    target.write_bytes(build())
    print(target, len(vertices), 'vertices', len(indices)//3, 'triangles', target.stat().st_size, 'bytes')
