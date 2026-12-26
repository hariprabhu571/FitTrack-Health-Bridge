#!/usr/bin/env python3
"""Theme-transparent derivative generation; preserve the exact pinned animation motion.

Conservative exterior mattes protect weak linework, including pale anatomy and
equipment. Ambiguous or low-confidence clips are packaged unchanged, never with
missing geometry. Derivation happens once at build time, never on Android.
"""
from __future__ import annotations
import argparse, concurrent.futures, hashlib, io, json, os, shutil, tempfile, time, zipfile
from pathlib import Path
import numpy as np
import scipy
from scipy import ndimage as ndi
import PIL
from PIL import Image, features

from verify_workout_apk import load_manifest, verify_media, verify_catalog, sha256, animation_info, COMMIT, COUNT, LICENSE_SHA256, source_attribution

PIPELINE = "theme-matte-v1"
DEPENDENCIES = ("13.0.0", "2.3.5", "1.17.0", "1.6.0")
QUALITY=90
APPROVED_GENERIC = {"45-side-bend", "barbell-bench-press", "smith-machine-squat", "leg-press", "lat-pulldown", "rowing-machine"}  # all poses visually reviewed
APPROVED_HIP = {"90-90-hip-switch"}

def runtime_fingerprint():
    current = (PIL.__version__, np.__version__, scipy.__version__, features.version("webp"))
    if current != DEPENDENCIES:
        raise RuntimeError(f"Install scripts/workout_theme_requirements.txt; expected {DEPENDENCIES}, got {current}")
    return sha256(Path(__file__).read_bytes() + json.dumps(current).encode())

def rgba_matte(rgb, alpha):
    a=np.asarray(alpha,dtype=np.float32)
    foreground=np.where(a[...,None]>0.01,(rgb-255*(1-a[...,None]))/np.maximum(a[...,None],.01),0)
    return np.rint(np.dstack((np.clip(foreground,0,255),a*255))).astype(np.uint8)

def flood(c):
    seed=np.zeros(c.shape,bool)
    seed[[0,-1]]=c[[0,-1]]
    seed[:,[0,-1]]=c[:,[0,-1]]
    return ndi.binary_propagation(seed,mask=c)

def generic(rgb, mini, chroma):
    # Exact treatment from the approved proof. Component-based, not global white-key.
    candidates=(mini>=226)&(chroma<=12)
    labels,_=ndi.label(candidates)
    areas=np.bincount(labels.ravel())
    high=np.bincount(labels.ravel(),weights=(mini>=245).ravel())
    eligible=(areas>=10)&(high/np.maximum(areas,1)>=.65)
    eligible[0]=False
    return np.where(eligible[labels],np.clip((245-mini)/(245-226),0,1),1.0),None

def hip(rgb, mini, chroma):
    # Reviewed all 16 poses. Closing the weak leg contours is essential;
    # retaining the original enclosed shadow is preferable to erasing a shin.
    r=8; y,x=np.ogrid[-r:r+1,-r:r+1]
    foreground=(mini<240)|(chroma>10)
    barrier=ndi.binary_closing(foreground,structure=x*x+y*y<=r*r)|foreground
    core=flood((mini>=242)&(chroma<=10)&~barrier)
    near=ndi.binary_dilation(core)&(mini>=226)&(chroma<=12)&~barrier
    return np.where(core,0,np.where(near,np.clip((242-mini)/(242-226),0,1),1.0)),None

def conservative(rgb, mini, chroma):
    # Clean component matte as in the approved proof, guarded by independent
    # strict contour connectivity. Unlike using an enlarged barrier as the
    # actual alpha mask, this does not leave artificial white edge streaks.
    h,w=mini.shape
    border=np.r_[mini[0],mini[-1],mini[:,0],mini[:,-1]]
    bc=np.r_[chroma[0],chroma[-1],chroma[:,0],chroma[:,-1]]
    bg=border[(border>=242)&(bc<=10)]
    if bg.size<border.size*.65:
        return None,"nonuniform-border"
    median=float(np.median(bg))
    if median<245 or np.percentile(bg,90)-np.percentile(bg,10)>9:
        return None,"nonuniform-border"
    candidate=(mini>=226)&(chroma<=12)
    labels,_=ndi.label(candidate)
    sizes=np.bincount(labels.ravel())
    high=np.bincount(labels.ravel(),weights=(mini>=max(243,median-5)).ravel())
    edge=np.zeros(len(sizes),bool)
    edge[np.r_[labels[0],labels[-1],labels[:,0],labels[:,-1]]]=True
    exterior=edge&(sizes>=30)&(high/np.maximum(sizes,1)>=.8)
    # A bright enclosed shape may be an equipment gap OR a white anatomical
    # surface. Without visual review there is no safe semantic distinction.
    # Preserve every enclosed component. Only the seven manually reviewed
    # sample animations above are allowed a custom wider treatment.
    exterior[0]=False
    alpha=np.where(exterior[labels],np.clip((245-mini)/(245-226),0,1),1.0)
    border_alpha=np.r_[alpha[0],alpha[-1],alpha[:,0],alpha[:,-1]]
    if int(np.count_nonzero(border_alpha<=.15)) < bg.size*.88 or np.mean(alpha<.5)<.18:
        return None,"background-incomplete"
    # Independent guard: closing dark/colored contours seals weak outlines.
    # Constant padding avoids pinning foreground to image edges.
    t=max(242,int(median)-11)
    dark=(mini<t-2)|(chroma>10)
    k=2*max(5,round(min(h,w)/48))+1
    barrier=ndi.minimum_filter(ndi.maximum_filter(dark,size=k,mode="constant",cval=0),size=k,mode="constant",cval=0)|dark
    strict=flood((mini>=t)&(chroma<=10)&~barrier)
    near=ndi.binary_dilation(strict,iterations=3)
    # More than this small antialias tolerance outside the independently safe
    # core may indicate a leak into white anatomy; fallback the whole clip.
    dispute=(alpha<.75)&~near
    if int(dispute.sum())>max(300,round(h*w*.004)):
        return None,"weak-outline-ambiguity"
    return alpha,None

def check_source_pixels(original, alpha, result):
    rgb=original[:,:,:3].astype(np.float32)
    mini=rgb.min(2);chroma=rgb.max(2)-mini
    protected=(mini<226)|(chroma>12)
    if np.any(alpha[protected]!=255):
        raise AssertionError("dark, colored or anatomical foreground altered")
    opaque=alpha==255
    if not np.array_equal(result[:,:,:3][opaque],original[:,:,:3][opaque]):
        raise AssertionError("opaque RGB altered before encoding")
    if np.count_nonzero(alpha<255)<original.shape[0]*original.shape[1]*.18:
        raise ValueError("background-incomplete")

def base_record(name, raw, source, info, mode, reason=None):
    return {"sourceSha256":source["sha256"],"sourceSize":source["size"],"sha256":sha256(raw),"size":len(raw),
            "mode":mode,"reason":reason,"animation":info}

def convert_bytes(name, raw, pinned):
    verify_media(name,raw,{name:pinned})
    info=animation_info(raw)
    stem=Path(name).stem
    im=Image.open(io.BytesIO(raw)); frames=[]; originals=[]; durations=[]
    def unchanged(reason):
        return raw,base_record(name,raw,pinned,info,"original",reason)
    for i in range(im.n_frames):
        im.seek(i);im.load()
        original=np.array(im.convert("RGBA"))
        if np.any(original[:,:,3]!=255):
            return unchanged("source-already-transparent")
        rgb=original[:,:,:3].astype(np.float32)
        mini=rgb.min(2);chroma=rgb.max(2)-mini
        if stem in APPROVED_GENERIC:
            alpha,reason=generic(rgb,mini,chroma)
        elif stem in APPROVED_HIP:
            alpha,reason=hip(rgb,mini,chroma)
        else:
            alpha,reason=conservative(rgb,mini,chroma)
        if reason:
            return unchanged(reason)
        treated=rgba_matte(rgb,alpha)
        try:check_source_pixels(original,treated[:,:,3],treated)
        except (AssertionError,ValueError) as e:return unchanged(str(e))
        frames.append(Image.fromarray(treated,"RGBA"));originals.append(original)
        durations.append(im.info["duration"])
    assert len(frames)==info["frames"] and durations==info["durations"]
    buf=io.BytesIO()
    frames[0].save(buf,format="WEBP",save_all=True,append_images=frames[1:],duration=durations,
        loop=info["loop"],lossless=False,quality=QUALITY,method=3)
    output=buf.getvalue()
    try:
        encoded_info=animation_info(output)
    except AssertionError:
        return unchanged("encoder-invalid-animation")
    if encoded_info!=info:
        return unchanged("encoder-changed-motion")
    # Decode every produced frame and verify its exact alpha + quality of the
    # unmodified anatomy and highlighted muscles; no silent frame merging.
    check=Image.open(io.BytesIO(output))
    total_error=total_count=0; highlight_error=highlight_count=0; total_alpha=0
    for i in range(check.n_frames):
        check.seek(i);check.load();decoded=np.array(check.convert("RGBA"))
        given=np.array(frames[i])
        if not np.array_equal(decoded[:,:,3],given[:,:,3]):
            return unchanged("encoder-alpha-mismatch")
        opaque=given[:,:,3]==255
        total_alpha+=int(np.count_nonzero(~opaque))
        diff=np.abs(decoded[:,:,:3].astype(np.int16)-originals[i][:,:,:3].astype(np.int16))
        total_error+=int(diff[opaque].sum());total_count+=int(opaque.sum()*3)
        muscle=opaque&(originals[i][:,:,:3].max(2).astype(int)-originals[i][:,:,:3].min(2).astype(int)>=35)
        highlight_error+=int(diff[muscle].sum());highlight_count+=int(muscle.sum()*3)
    mae=total_error/max(total_count,1); hmae=highlight_error/max(highlight_count,1)
    if mae>2.5 or hmae>3.5 or not total_alpha:
        return unchanged("encoder-color-quality")
    entry=base_record(name,output,pinned,info,"themed")
    entry["opaqueMeanColorError"]=round(mae,5)
    entry["highlightMeanColorError"]=round(hmae,5)
    entry["modifiedAlphaPixels"]=total_alpha
    return output,entry

def _job(args):
    name,src,dest,pinned,cache_root=args
    src=Path(src);dest=Path(dest)
    raw=src.read_bytes()
    verify_media(name,raw,{name:pinned})
    info=animation_info(raw)
    cache=Path(cache_root)/name if cache_root else None
    meta=cache.with_suffix(".json") if cache else None
    if cache and cache.is_file() and meta.is_file():
        try:
            entry=json.loads(meta.read_text())
            candidate=cache.read_bytes()
            assert entry["sourceSha256"]==pinned["sha256"] and entry["sourceSize"]==len(raw)
            assert entry["sha256"]==sha256(candidate) and entry["size"]==len(candidate)
            assert entry["animation"]==info and animation_info(candidate)==info
            assert entry["mode"] in ("original","themed")
            if entry["mode"]=="original": assert candidate==raw
            else: assert entry["sha256"]!=pinned["sha256"] and entry["modifiedAlphaPixels"]>0
            result=candidate
        except (OSError,ValueError,KeyError,AssertionError):
            result,entry=convert_bytes(name,raw,pinned)
    else:
        result,entry=convert_bytes(name,raw,pinned)
    if cache:
        cache.parent.mkdir(parents=True,exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=cache.parent,delete=False) as out:
            out.write(result);p=Path(out.name)
        p.replace(cache)
        with tempfile.NamedTemporaryFile(dir=meta.parent,mode="w",encoding="utf-8",delete=False) as out:
            json.dump(entry,out,sort_keys=True,separators=(",",":"));p=Path(out.name)
        p.replace(meta)
    dest.write_bytes(result)
    return name,entry

def transform_catalog(stage, cache_root=None, workers=None):
    """stage must have independently verified ORIGINAL media, catalog and license."""
    stage=Path(stage)
    manifest=load_manifest()
    fingerprint=runtime_fingerprint()
    media=stage/"media"
    assert {p.relative_to(stage).as_posix() for p in media.glob("*.webp")}==set(manifest)
    verify_catalog((stage/"catalog.json").read_bytes(),manifest)
    assert sha256((stage/"LICENSE").read_bytes())==LICENSE_SHA256
    cache=Path(cache_root)/COMMIT/fingerprint if cache_root else None
    workers=workers or min(8,max(1,os.cpu_count() or 1))
    start=time.monotonic()
    with tempfile.TemporaryDirectory(dir=stage) as temp:
        folder=Path(temp)/"media";folder.mkdir()
        args=[(name,stage/name,folder/Path(name).name,pinned,str(cache) if cache else None)
                for name,pinned in sorted(manifest.items())]
        entries={}
        with concurrent.futures.ProcessPoolExecutor(max_workers=workers) as pool:
            futures=[pool.submit(_job,a) for a in args]
            for i,f in enumerate(concurrent.futures.as_completed(futures),1):
                name,entry=f.result();entries[name]=entry
                if i%100==0 or i==COUNT: print(f"Theme media audited {i}/{COUNT}; elapsed {time.monotonic()-start:.0f}s",flush=True)
        assert len(entries)==COUNT
        themed=sum(e["mode"]=="themed" for e in entries.values())
        data={"pipeline":PIPELINE,"fingerprint":fingerprint,"commit":COMMIT,
              "sourceCount":COUNT,"themedCount":themed,"originalCount":COUNT-themed,
              "mediaBytes":sum(e["size"] for e in entries.values()),"files":entries}
        (stage/"derivative-manifest.json").write_text(json.dumps(data,sort_keys=True,separators=(",",":")),encoding="utf-8")
        (stage/"attribution.txt").write_text(source_attribution(data),encoding="utf-8")
        # Only one version is packaged for every exercise.
        shutil.rmtree(media);folder.rename(media)
    print(f"Complete theme audit: {themed} adapted, {COUNT-themed} original safe fallbacks, {data['mediaBytes']:,} bytes",flush=True)
    return data

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--source-apk",type=Path,required=True,help="only for independent preflight against an ORIGINAL verified APK")
    p.add_argument("--output",type=Path,required=True)
    p.add_argument("--cache-root",type=Path)
    p.add_argument("--workers",type=int)
    a=p.parse_args()
    # Preflight takes the exact pinned original blobs from the prior signed APK.
    from verify_workout_apk import verify_original_apk, PREFIX
    verify_original_apk(a.source_apk)
    a.output.mkdir(parents=True,exist_ok=True)
    (a.output/"media").mkdir(exist_ok=True)
    with zipfile.ZipFile(a.source_apk) as z:
        for name in list(load_manifest())+["catalog.json","LICENSE"]:
            (a.output/name).write_bytes(z.read(PREFIX+name))
    transform_catalog(a.output,a.cache_root,a.workers)

if __name__=="__main__":main()
