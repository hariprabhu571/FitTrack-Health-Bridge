"""Offline conversion of pinned CC BY 4.0 human-muscle-rig reference asset.
No model code is executed. Keep real mesh geometry, normals and per-face source
cell identity; adapt palette to show separate superficial muscle structures.
"""
import argparse, colorsys, gzip, hashlib, json, struct, zipfile
from pathlib import Path
import numpy as np

PIN="2c211d55fe206a36a424148c1c5f18689922fe29b2f0ae731b1cab9257fe7421"
PREFIX="human-muscle-rig-male-1.1.1/human-muscle-rig."
REGIONS=["HEAD","NECK","CHEST","WAIST","HIP","UPPER_ARM","FOREARM","WRIST","HAND","THIGH","LOWER_LEG","FOOT"]

def main():
 p=argparse.ArgumentParser();p.add_argument("archive",type=Path);p.add_argument("output",type=Path);args=p.parse_args()
 raw=args.archive.read_bytes()
 assert hashlib.sha256(raw).hexdigest()==PIN,"Unexpected source archive"
 with zipfile.ZipFile(args.archive) as z:
  b=z.read(PREFIX+"lite.glb");meta=json.loads(z.read(PREFIX+"json"))
  sums=z.read(PREFIX+"SHA256SUMS").decode().splitlines()
  digest=hashlib.sha256(b).hexdigest()
  assert any(digest in line and "human-muscle-rig.lite.glb" in line for line in sums)
 assert meta["license"]=="CC-BY-4.0" and meta["version"]=="1.1.1"
 magic,version,total=struct.unpack_from("<4sII",b,0);assert magic==b"glTF" and version==2 and total==len(b)
 ln,kind=struct.unpack_from("<II",b,12);assert kind==0x4e4f534a
 j=json.loads(b[20:20+ln]);bl,kind=struct.unpack_from("<II",b,20+ln);assert kind==0x004e4942
 binary=b[28+ln:28+ln+bl]
 assert not j.get("extensionsRequired") and len(j["meshes"])==1 and len(j["meshes"][0]["primitives"])==1
 primitive=j["meshes"][0]["primitives"][0]
 def access(i):
  a=j["accessors"][i];v=j["bufferViews"][a["bufferView"]];dim={"SCALAR":1,"VEC2":2,"VEC3":3}[a["type"]]
  dt=np.dtype({5126:"<f4",5123:"<u2"}[a["componentType"]]);assert "sparse" not in a and v.get("byteStride",dim*dt.itemsize)==dim*dt.itemsize
  return np.frombuffer(binary,dtype=dt,count=a["count"]*dim,offset=v.get("byteOffset",0)+a.get("byteOffset",0)).reshape(a["count"],dim)
 pos=access(primitive["attributes"]["POSITION"]);norm=access(primitive["attributes"]["NORMAL"]);uv=access(primitive["attributes"]["TEXCOORD_0"]);ix=access(primitive["indices"]).ravel()
 assert len(ix)==117972 and ix.max()<len(pos) and ix.size%3==0
 assert np.isfinite(pos).all() and np.isfinite(norm).all() and np.isfinite(uv).all()
 # Documented model axes: metres, +Y up, +Z front. Static rest-pose
 # vertices already carry world coordinates, and no mesh-node transform.
 meshnode=[n for n in j["nodes"] if "mesh" in n];assert len(meshnode)==1 and not any(k in meshnode[0] for k in ("translation","rotation","scale","matrix"))
 pos=pos.astype(np.float64);center=(pos[:,1].min()+pos[:,1].max())/2
 scale=1.86/(pos[:,1].max()-pos[:,1].min());pos[:,1]-=center;pos[:,2]-=(pos[:,2].min()+pos[:,2].max())/2;pos*=scale
 assert np.abs(pos).max()<1.0
 normal=norm/np.linalg.norm(norm,axis=1)[:,None];assert np.isfinite(normal).all()
 cells=np.floor(uv[:,0]*512).astype(int);assert np.all((cells>=0)&(cells<512))
 faces=cells[ix].reshape(-1,3);assert np.all(faces==faces[:,0,None]),"Mixed semantic cell within face"
 structures={v["cell"]:v for v in meta["structures"]};ids={v["id"]:v for v in meta["structures"]}
 for patch in meta["patches"]:structures[patch["cell"]]=ids[patch["covering"]]
 assert set(cells)<=structures.keys()
 def color(cell):
  st=structures[cell];layer=st["layer"]
  if layer=="muscles":
   # Stable variation between actual source anatomical structures, not data.
   code=int.from_bytes(hashlib.sha256(st.get("base",st["id"]).encode()).digest()[:4],"big")
   hue=.005+(code%100)/100*.038
   sat=.46+((code>>8)%100)/100*.24
   val=.79+((code>>16)%100)/100*.14
   return colorsys.hsv_to_rgb(hue,sat,val)
  if layer=="bones":return (.91,.84,.72)
  if layer=="connective":return (.84,.79,.73)
  return (.78,.72,.67)
 color_array=np.array([color(c) for c in cells],dtype=np.float64)
 # Preserve source's baked UV occlusion band at restrained strength; renderer
 # applies its own light separately. No medical quantity encoded in color.
 shade=np.clip((uv[:,1]*8-.5)/7,0,1)*.32+.68
 color_array*=shade[:,None]
 # Retain existing tape-region pick mapping on normalized coordinates, with
 # triangle ownership coherent for the native picker.
 tri=pos[ix].reshape(-1,3,3).mean(axis=1)
 def region(x,y):
  u=abs(x)
  if y>.71:return 0
  if y>.608 and u<.103:return 1
  if u>.216 and y>.25:return 5
  if u>.241 and y>.045:return 6
  if u>.25 and y>-.13:return 7
  if u>.25 and y>-.23:return 8
  if y>.375:return 2
  if y>.129:return 3
  if y>-.055:return 4
  if y>-.43:return 9
  if y>-.815:return 10
  return 11
 rid=np.repeat(np.array([region(x,y) for x,y,z in tri],dtype=np.uint8),3)
 assert len(set(rid))==12
 # Packed x/y/z (big-endian int16), normalized normal (int8), macro region
 # (uint8), RGB (uint8). 13 bytes per triangle vertex; gzip deterministic.
 dtype=np.dtype([("position",">i2",(3,)),("normal","i1",(3,)),("region","u1"),("rgb","u1",(3,))])
 out=np.empty(len(ix),dtype=dtype);out["position"]=np.rint(pos[ix]*30000).astype(">i2");out["normal"]=np.rint(normal[ix]*127).astype("i1");out["region"]=rid;out["rgb"]=np.rint(color_array[ix]*255).astype("u1")
 assert out.dtype.itemsize==13
 payload=struct.pack(">4sII",b"FTMA",1,len(ix))+out.tobytes()
 args.output.write_bytes(gzip.compress(payload,compresslevel=9,mtime=0))
 print("SOURCE GLB SHA256",digest,"ASSET SHA256",hashlib.sha256(args.output.read_bytes()).hexdigest())
 print("triangles",len(ix)//3,"vertices",len(ix),"visible source cells",len(set(cells)),"muscle structures",sum(1 for c in set(cells) if c in {v["cell"] for v in meta["structures"]} and structures[c]["layer"]=="muscles"),"region counts",dict(zip(REGIONS,np.bincount(rid,minlength=12))),"asset bytes",args.output.stat().st_size)

if __name__=="__main__":main()
