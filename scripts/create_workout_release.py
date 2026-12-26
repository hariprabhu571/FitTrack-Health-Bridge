#!/usr/bin/env python3
"""Build deterministic PUBLIC-only release packs from CI-verified workout artwork.
Does not publish to GitHub or read any private body/health assets. The compact
bootstrap is separately pinned by SHA in the next APK's build source.
"""
from pathlib import Path
from io import BytesIO
import argparse,hashlib,json,struct,zipfile
from PIL import Image
from verify_workout_apk import COMMIT,COUNT,PREFIX,load_manifest,sha256,verify_apk,verify_derivative_manifest,verify_catalog,animation_info,LICENSE_SHA256,source_attribution

SCHEMA=1
MAX_PACK=4*1024*1024
PACK_TARGET=MAX_PACK-16384
MAX_THUMB=30000
MAX_BOOTSTRAP=25_000_000
REPOSITORY="hariprabhu571/FitTrack-Health-Bridge"

def dump(obj):
    return json.dumps(obj,sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()

def zip_write(z,name,data,compressed=False):
    i=zipfile.ZipInfo(name,(1980,1,1,0,0,0))
    i.create_system=3;i.external_attr=0o100644<<16
    z.writestr(i,data,compress_type=zipfile.ZIP_DEFLATED if compressed else zipfile.ZIP_STORED,compresslevel=9 if compressed else None)

def read_offset(file_path,info):
    with file_path.open("rb") as f:
        f.seek(info.header_offset);h=f.read(30)
        assert h[:4]==b"PK\x03\x04"
        flags,method=struct.unpack_from("<HH",h,6)
        n,e=struct.unpack_from("<HH",h,26)
        assert not flags&1 and method==0 and info.compress_type==zipfile.ZIP_STORED
        return info.header_offset+30+n+e

def make_thumb(raw):
    im=Image.open(BytesIO(raw));im.seek(0);im.load()
    first=im.convert("RGBA")
    opaque=first.getextrema()[3]==(255,255)
    first.thumbnail((192,192),Image.Resampling.LANCZOS)
    b=BytesIO();first.save(b,"WEBP",lossless=False,quality=78,method=4)
    thumb=b.getvalue()
    assert len(thumb)<=MAX_THUMB
    test=Image.open(BytesIO(thumb));assert test.n_frames==1 and max(test.size)<=192
    return thumb,opaque

def verify_release_assets(release_dir,manifest,source_derivative):
    assert manifest["schema"]==SCHEMA and manifest["sourceCommit"]==COMMIT
    assert len(manifest["entries"])==COUNT
    original=load_manifest();verify_derivative_manifest(source_derivative,original)
    assert set("media/"+i+".webp" for i in manifest["entries"])==set(original)
    expected_packs=set(manifest["packs"])
    assert expected_packs=={p.name for p in release_dir.glob("workout-pack-*.zip")}
    for pack_name,p in manifest["packs"].items():
        path=release_dir/pack_name;raw=path.read_bytes()
        assert len(raw)==p["size"]<=MAX_PACK and sha256(raw)==p["sha256"]
        with zipfile.ZipFile(path) as z:
            selected={k:e for k,e in manifest["entries"].items() if e["pack"]==pack_name}
            assert set(z.namelist())=={i+".webp" for i in selected}
            assert len(z.namelist())==len(selected)
            for i,e in selected.items():
                entry=z.getinfo(i+".webp");d=source_derivative["files"]["media/"+i+".webp"]
                assert e["sourceSha256"]==original["media/"+i+".webp"]["sha256"]
                assert e["sha256"]==d["sha256"] and e["size"]==d["size"]
                assert e["mode"]==d["mode"] and e["pack"]==pack_name
                assert e["offset"]==read_offset(path,entry)
                # Verify exact byte-range retrieval and ZIP interpretation.
                chunk=raw[e["offset"]:e["offset"]+e["size"]]
                assert chunk==z.read(entry) and sha256(chunk)==e["sha256"]
                assert animation_info(chunk)==d["animation"]
    assert manifest["mediaBytes"]==sum(x["size"] for x in manifest["entries"].values())

def create(apk,independent_manifest,out,lock_path):
    # CI has already checked source blobs and transformations. The caller must
    # independently establish signed APK identity and CI verifier success before
    # any release publication. No private APK files are copied.
    verify_apk(apk,independent_manifest)
    derivative_bytes=independent_manifest.read_bytes();derivative=json.loads(derivative_bytes)
    tag="fittrack-workout-media-v1-"+sha256(derivative_bytes)[:16]
    out.mkdir(parents=True,exist_ok=False)
    manifest={"schema":SCHEMA,"releaseTag":tag,"sourceCommit":COMMIT,
              "derivativeManifestSha256":sha256(derivative_bytes),"mediaBytes":derivative["mediaBytes"],
              "packs":{},"entries":{}}
    thumbs={};pending=[];pending_bytes=0;pack_index=0
    def flush():
        nonlocal pending,pending_bytes,pack_index
        if not pending:return
        pack_index+=1;pack_name=f"workout-pack-{pack_index:03d}.zip";path=out/pack_name
        with zipfile.ZipFile(path,"w") as z:
            for id,raw in pending:zip_write(z,id+".webp",raw)
        pack=path.read_bytes()
        assert len(pack)<=MAX_PACK
        manifest["packs"][pack_name]={"size":len(pack),"sha256":sha256(pack)}
        with zipfile.ZipFile(path) as z:
            for id,raw in pending:
                info=z.getinfo(id+".webp")
                manifest["entries"][id].update(pack=pack_name,offset=read_offset(path,info))
        pending=[];pending_bytes=0
    with zipfile.ZipFile(apk) as z:
        catalog=z.read(PREFIX+"catalog.json");lic=z.read(PREFIX+"LICENSE")
        assert sha256(lic)==LICENSE_SHA256;verify_catalog(catalog,load_manifest())
        for name,data in sorted(derivative["files"].items()):
            id=Path(name).stem;raw=z.read(PREFIX+name)
            assert len(raw)<=PACK_TARGET and sha256(raw)==data["sha256"]
            if pending_bytes+len(raw)+200>PACK_TARGET:flush()
            thumb,opaque=make_thumb(raw);thumbs[id]=thumb
            manifest["entries"][id]={"size":len(raw),"sha256":data["sha256"],"sourceSha256":data["sourceSha256"],
                                     "mode":data["mode"],"blueprint":data["mode"]=="original" and opaque,
                                     "thumbnailSize":len(thumb),"thumbnailSha256":sha256(thumb)}
            pending.append((id,raw));pending_bytes+=len(raw)+200
        flush()
        attr=(source_attribution(derivative)+"Full animations are hosted in a public GitHub release and downloaded individually when requested. "
              "Small offline thumbnails were generated from each first frame; original motion and muscle colors are retained. "
              "Workout records and personal health information are not part of this release.\n").encode()
        bootstrap_items={"catalog.json":catalog,"LICENSE":lic,"attribution.txt":attr,
                         "derivative-manifest.json":derivative_bytes,"media-release.json":dump(manifest)}
        bootstrap_items.update({f"thumbs/{id}.webp":raw for id,raw in thumbs.items()})
        boot=out/"workout-bootstrap.zip"
        with zipfile.ZipFile(boot,"w") as zz:
            for name,data in sorted(bootstrap_items.items()):
                zip_write(zz,name,data,compressed=not name.endswith(".webp"))
        assert boot.stat().st_size<=MAX_BOOTSTRAP
    (out/"LICENSE.txt").write_bytes(lic)
    (out/"ATTRIBUTION.txt").write_bytes(attr)
    (out/"media-release.json").write_bytes(dump(manifest))
    verify_release_assets(out,manifest,derivative)
    lock={"schema":SCHEMA,"repository":REPOSITORY,"releaseTag":tag,
          "bootstrapSha256":sha256(boot.read_bytes()),"bootstrapSize":boot.stat().st_size,
          "manifestSha256":sha256(dump(manifest)),"sourceCommit":COMMIT}
    lock_path.write_bytes(dump(lock)+b"\n")
    print(f"Verified {COUNT} individually addressed WebP animations in {len(manifest['packs'])} release packs; {manifest['mediaBytes']:,} artwork bytes.")
    print(f"Public bootstrap size {boot.stat().st_size:,} bytes; release tag {tag}. No publishing performed.")

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--apk",type=Path,required=True)
    p.add_argument("--derivative-manifest",type=Path,required=True)
    p.add_argument("--output",type=Path,required=True)
    p.add_argument("--lock",type=Path,required=True)
    a=p.parse_args();create(a.apk,a.derivative_manifest,a.output,a.lock)
