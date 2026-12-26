#!/usr/bin/env python3
"""Package the pinned CC BY 4.0 workout dataset. No network is needed on-device."""
from pathlib import Path
import argparse, hashlib, json, re, shutil, subprocess, tempfile
from verify_workout_apk import verify_media, load_manifest, verify_catalog
from theme_workout_assets import transform_catalog

COMMIT = "02e4fd1a676455a4a7624d8d2d96cb8e2fd59e70"
REPO = "https://github.com/laurentwu/open-exercises-dataset.git"
COUNT, WEBP_BYTES = 1157, 149702044
PATTERNS = ["/exercises/", "/locales/en/exercises/", "/media/*.webp", "/LICENSE", "/meta.json"]

def git(cwd, *args):
    return subprocess.check_output(["git", "-C", str(cwd), *args], text=True).strip()

def blob(data):
    return hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()

def prepare(src, dest, derivative_cache_root=None):
    assert git(src,"rev-parse","HEAD")==COMMIT,"unexpected upstream commit"
    tree={}
    for line in git(src,"ls-tree","-r","HEAD").splitlines():
        info,path=line.split("\t",1)
        tree[path]=info.split()[-1]
    def checked(path):
        data=(src/path).read_bytes()
        assert path in tree and blob(data)==tree[path],f"Git blob mismatch: {path}"
        return data

    files=sorted(p for p in tree if re.fullmatch(r"exercises/[a-z0-9-]+\.json",p))
    assert len(files)==COUNT, f"expected {COUNT} records, got {len(files)}"
    manifest=load_manifest()
    assert set(manifest)=={f"media/{Path(p).stem}.webp" for p in files},"Pinned media manifest differs from catalog"
    records=[]; byte_count=0
    dest.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest.parent) as td:
        stage=Path(td)/"workout";media=stage/"media";media.mkdir(parents=True)
        for path in files:
            exercise=json.loads(checked(path));id=exercise["id"]
            assert path==f"exercises/{id}.json" and re.fullmatch(r"[a-z0-9][a-z0-9-]{0,100}",id)
            en=json.loads(checked(f"locales/en/exercises/{id}.json"))
            assert set(exercise["metrics"])<=set(("weight","reps","duration","distance"))
            assert isinstance(en["name"],str) and en["name"].strip()==en["name"] and len(en["name"])<=80
            webp=checked(f"media/{id}.webp")
            verify_media(f"media/{id}.webp",webp,manifest)
            (media/f"{id}.webp").write_bytes(webp);byte_count+=len(webp)
            record={**exercise,**en}
            records.append(record)
        assert len({r["id"] for r in records})==COUNT and len(list(media.glob("*.webp")))==COUNT
        assert byte_count==WEBP_BYTES,(byte_count,WEBP_BYTES)
        catalog=json.dumps({"commit":COMMIT,"license":"CC-BY-4.0","exercises":records},ensure_ascii=False,separators=(",",":")).encode("utf-8")
        verify_catalog(catalog,manifest)
        (stage/"catalog.json").write_bytes(catalog)
        (stage/"LICENSE").write_bytes(checked("LICENSE"))
        try:
            transform_catalog(stage,derivative_cache_root)
        except Exception as error:
            raise RuntimeError("Verified source is intact; theme adaptation failed") from error
        if dest.exists():shutil.rmtree(dest)
        shutil.move(str(stage),str(dest))
    print(f"Verified {COUNT} animated WebP assets, {byte_count:,} bytes from {COMMIT}")

def checkout(src):
    src.mkdir(parents=True,exist_ok=True)
    git(src,"init","-q")
    git(src,"remote","add","origin",REPO)
    git(src,"sparse-checkout","init","--no-cone")
    git(src,"sparse-checkout","set","--no-cone",*PATTERNS)
    git(src,"fetch","--depth=1","--filter=blob:none","origin",COMMIT)
    git(src,"checkout","--detach",COMMIT)

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--output",type=Path,required=True)
    parser.add_argument("--source",type=Path,help="optional local sparse checkout at the exact pinned commit")
    parser.add_argument("--cache-root",type=Path,help="optional build/CI cache for the source checkout")
    parser.add_argument("--derivative-cache-root",type=Path,help="optional build-only cache of verified theme derivatives")
    args=parser.parse_args()
    dest=args.output.resolve()
    if args.source:
        prepare(args.source.resolve(),dest,args.derivative_cache_root)
    elif args.cache_root:
        # Every cached checkout is revalidated against both the pinned commit
        # and the independent SHA-256/size/animation manifest before packaging.
        # Lock writes so concurrent local builds cannot observe an incomplete cache.
        import fcntl
        cache=args.cache_root.resolve()
        cache.mkdir(parents=True,exist_ok=True)
        src=cache/COMMIT
        with (cache/(COMMIT+".lock")).open("w") as lock:
            fcntl.flock(lock,fcntl.LOCK_EX)
            if src.exists():
                try:
                    prepare(src,dest,args.derivative_cache_root)
                    return
                except (AssertionError, OSError, ValueError, subprocess.CalledProcessError):
                    print("Invalid cached workout checkout; discarding it and fetching pinned source")
                    shutil.rmtree(src)
            # Fetch in a sibling temp directory; publish the checked checkout
            # atomically to the cache only after every asset has been verified.
            with tempfile.TemporaryDirectory(prefix=COMMIT+"-",dir=cache) as td:
                stage=Path(td)/"checkout"
                checkout(stage)
                prepare(stage,dest,args.derivative_cache_root)
                stage.rename(src)
    else:
        with tempfile.TemporaryDirectory(prefix="fittrack-workout-") as td:
            src=Path(td)
            checkout(src)
            prepare(src,dest,args.derivative_cache_root)

if __name__=="__main__":main()
