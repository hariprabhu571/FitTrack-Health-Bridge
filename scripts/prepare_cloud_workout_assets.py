#!/usr/bin/env python3
"""Install only the small SHA-pinned bootstrap in the APK; no animations."""
from pathlib import Path
import argparse, hashlib, io, json, os, re, shutil, tempfile, urllib.parse, urllib.request, zipfile
from verify_workout_apk import COMMIT,COUNT,LICENSE_SHA256,load_manifest,sha256,verify_catalog,verify_derivative_manifest,source_attribution

MAX_BOOTSTRAP=25_000_000
MAX_PACK=4*1024*1024
REPO="hariprabhu571/FitTrack-Health-Bridge"
HEX=re.compile(r"[0-9a-f]{64}")
TAG=re.compile(r"fittrack-workout-media-v1-[0-9a-f]{16}")
PACK=re.compile(r"workout-pack-[0-9]{3}\.zip")

def read_lock(path):
    x=json.loads(path.read_text())
    assert x["schema"]==1 and x["repository"]==REPO and x["sourceCommit"]==COMMIT
    assert TAG.fullmatch(x["releaseTag"]) and HEX.fullmatch(x["bootstrapSha256"]) and HEX.fullmatch(x["manifestSha256"])
    assert 0<x["bootstrapSize"]<=MAX_BOOTSTRAP
    return x

def allowed(url):
    p=urllib.parse.urlparse(url)
    return p.scheme=="https" and p.hostname in {"github.com","objects.githubusercontent.com","release-assets.githubusercontent.com"} and p.username is None and p.password is None and p.port in (None,443)

class Redirect(urllib.request.HTTPRedirectHandler):
    max_redirections=5
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        assert allowed(newurl),"Unexpected public release redirect"
        return super().redirect_request(req,fp,code,msg,headers,newurl)

def get_bootstrap(lock,local=None,cache_root=None):
    def check(data):
        assert len(data)==lock["bootstrapSize"] and sha256(data)==lock["bootstrapSha256"],"Pinned public bootstrap integrity failure"
        return data
    if local:return check(local.read_bytes())
    cache=cache_root/(lock["bootstrapSha256"]+".zip") if cache_root else None
    if cache and cache.is_file():
        try:return check(cache.read_bytes())
        except AssertionError:cache.unlink()
    url=f"https://github.com/{REPO}/releases/download/{lock['releaseTag']}/workout-bootstrap.zip"
    request=urllib.request.Request(url,headers={"Accept-Encoding":"identity","User-Agent":"FitTrack-Workout-Build"})
    with urllib.request.build_opener(Redirect()).open(request,timeout=30) as res:
        assert allowed(res.geturl())
        data=check(res.read(lock["bootstrapSize"]+1))
    if cache:
        cache.parent.mkdir(parents=True,exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=cache.parent,delete=False) as f:f.write(data);temp=Path(f.name)
        temp.replace(cache)
    return data

def verify_bootstrap(raw,lock):
    assert len(raw)==lock["bootstrapSize"] and sha256(raw)==lock["bootstrapSha256"]
    original=load_manifest()
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        names=z.namelist()
        expected={"catalog.json","LICENSE","attribution.txt","derivative-manifest.json","media-release.json"}
        expected|={f"thumbs/{name.split('/')[-1]}" for name in original}
        assert len(names)==len(set(names))==len(expected) and set(names)==expected
        assert sum(i.file_size for i in z.infolist())<=MAX_BOOTSTRAP
        verify_catalog(z.read("catalog.json"),original)
        assert sha256(z.read("LICENSE"))==LICENSE_SHA256
        dbytes=z.read("derivative-manifest.json");d=json.loads(dbytes);verify_derivative_manifest(d,original)
        manifest_bytes=z.read("media-release.json")
        assert sha256(manifest_bytes)==lock["manifestSha256"]
        m=json.loads(manifest_bytes)
        assert m["schema"]==1 and m["releaseTag"]==lock["releaseTag"] and TAG.fullmatch(m["releaseTag"])
        assert m["sourceCommit"]==COMMIT and m["derivativeManifestSha256"]==sha256(dbytes)
        assert m["mediaBytes"]==d["mediaBytes"] and len(m["entries"])==COUNT
        assert set("media/"+id+".webp" for id in m["entries"])==set(original)
        assert 1<=len(m["packs"])<=999
        used={}
        for id,e in m["entries"].items():
            name=f"media/{id}.webp";q=d["files"][name];p=m["packs"][e["pack"]]
            assert PACK.fullmatch(e["pack"]) and HEX.fullmatch(p["sha256"]) and 0<p["size"]<=MAX_PACK
            assert e["sourceSha256"]==original[name]["sha256"] and e["sha256"]==q["sha256"]
            assert e["size"]==q["size"] and e["mode"]==q["mode"]
            assert 0<=e["offset"] and e["offset"]+e["size"]<=p["size"]
            assert isinstance(e["blueprint"],bool)
            assert not e["blueprint"] or e["mode"]=="original"
            used.setdefault(e["pack"],[]).append((e["offset"],e["offset"]+e["size"]))
            thumb=z.read(f"thumbs/{id}.webp")
            assert len(thumb)==e["thumbnailSize"]<=30000 and sha256(thumb)==e["thumbnailSha256"]
            assert thumb[:4]==b"RIFF" and thumb[8:12]==b"WEBP"
            # A thumbnail is never a disguised animated download.
            assert int.from_bytes(thumb[4:8],"little")+8==len(thumb)
            pos=12
            while pos+8<=len(thumb):
                kind=thumb[pos:pos+4];n=int.from_bytes(thumb[pos+4:pos+8],"little")
                assert pos+8+n<=len(thumb) and kind not in (b"ANIM",b"ANMF")
                if kind==b"VP8X":assert n==10 and not (thumb[pos+8]&2)
                pos+=8+n+(n%2)
            assert pos==len(thumb)
        assert set(used)==set(m["packs"])
        for ranges in used.values():
            end=0
            for start,stop in sorted(ranges):assert start>=end;end=stop
        attr=z.read("attribution.txt").decode()
        assert attr.startswith(source_attribution(d))
        assert "public GitHub release" in attr and "personal health information are not part of this release" in attr
        return m,{name:z.read(name) for name in names}

def prepare(raw,lock,output):
    manifest,files=verify_bootstrap(raw,lock)
    output.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        stage=Path(temp)/"workout";stage.mkdir()
        for name,data in files.items():
            p=stage/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(data)
        if output.exists():shutil.rmtree(output)
        stage.rename(output)
    print(f"Verified compact bootstrap: {len(manifest['entries'])} offline thumbnails; no full animations in APK; {len(manifest['packs'])} public release packs.")

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--output",type=Path,required=True)
    parser.add_argument("--lock",type=Path,default=Path(__file__).with_name("workout_release_lock.json"))
    parser.add_argument("--bundle",type=Path,help="Local verified bootstrap override for unpublished release tests")
    parser.add_argument("--cache-root",type=Path)
    a=parser.parse_args();l=read_lock(a.lock);prepare(get_bootstrap(l,a.bundle,a.cache_root),l,a.output)
