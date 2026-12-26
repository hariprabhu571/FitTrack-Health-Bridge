"""Synthetic private-model compatibility fixture, never artist/body data.

A flat two-sided indexed calibration board with deliberate zero authored
coverage along subgroup seams. V3 is the legacy format still accepted by the
new renderer. The separate waist plane exercises the spatial waist guide.
"""
import gzip
import struct

# Enum ordinals are the stable FTAB public schema. Rows run bottom to top.
ROWS=((8,0),(10,11),(4,9),(6,7),(13,5),(12,2),(0,1))
LABELS={2:"Chest",5:"Upper arm",9:"Thigh",10:"Calf",12:"Shoulders",13:"Back"}
BOARD_X=.22
BOARD_Y=-.70
PANEL_WIDTH=.18
PANEL_HEIGHT=.20
NX=8
NY=10


def panel_for(label):
    region=next(id for id,name in LABELS.items() if name==label)
    row,col=next((r,c) for r,ids in enumerate(ROWS) for c,v in enumerate(ids) if v==region)
    neighbor=ROWS[row][1-col]
    return region,row,col,neighbor


def build_fixture():
    points=[];normals=[];coverage=[];faces=[]
    def grid(x0,y0,dx,dy,nx,ny,z,region_for,waist=False):
        base=len(points)
        for iy in range(ny+1):
            for ix in range(nx+1):
                points.append((x0+dx*ix,y0+dy*iy,z))
                normals.append((0,0,127 if z>0 else -127))
                # Legacy authored coverage deliberately zero at internal
                # subgroup seams. The new union tint must not inherit holes.
                coverage.append(0 if not waist and ix%NX==NX//2 else 255)
        def vertex(ix,iy):return base+iy*(nx+1)+ix
        for iy in range(ny):
            for ix in range(nx):
                region,group=region_for(ix,iy,z)
                a,b,c,d=vertex(ix,iy),vertex(ix+1,iy),vertex(ix+1,iy+1),vertex(ix,iy+1)
                triples=((a,b,c),(a,c,d)) if z>0 else ((a,c,b),(a,d,c))
                faces.extend((*tri,region,group) for tri in triples)
    def board_group(ix,iy,z):
        region=ROWS[iy//NY][ix//NX]
        # Unsupported groups remain zero. Every tested non-waist region has
        # at least two distinct legal groups; use distinct posterior groups on
        # the legs to exercise their true rear subgroup palette.
        group=1+(ix%NX>=NX//2) if region in LABELS else 0
        if z<0 and region in (9,10):group+=2
        return region,int(group)
    for z in (.13,-.13):
        grid(BOARD_X,BOARD_Y,PANEL_WIDTH/NX,PANEL_HEIGHT/NY,2*NX,len(ROWS)*NY,z,board_group)
        grid(-.18,.05,.02,.02,18,18,z,lambda ix,iy,z:(3,1 if iy>=9 else 2),waist=True)
    assert set(f[3] for f in faces)==set(range(14))
    return points,normals,coverage,faces


def write_v3(path):
    points,normals,coverage,faces=build_fixture()
    with gzip.open(path,"wb") as out:
        out.write(struct.pack(">5i",0x46544142,3,len(points),len(faces),3))
        for variant in range(3):
            # Exact existing synthetic 32y/178cm demo ANSUR reference,
            # not personal tape data: keep the color board un-deformed.
            out.write(struct.pack(">8f",37.095156028,95.516014686,81.666355873,92.725590823,31.694169749,17.057972069,54.698421183,35.769661687))
            for xyz,normal in zip(points,normals):
                out.write(struct.pack(">3h3b",*(round(v*30000) for v in xyz),*normal))
        for face in faces:
            out.write(struct.pack(">3i2B",*face))
        out.write(bytes(coverage))
