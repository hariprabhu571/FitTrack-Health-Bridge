#!/usr/bin/env python3
"""Assert actual signed compact APK, not just its generated input directory."""
import argparse,zipfile
from pathlib import Path
from prepare_cloud_workout_assets import read_lock, get_bootstrap, verify_bootstrap
PREFIX="assets/workout/"
def verify(apk,lock,local,cached):
    raw=get_bootstrap(lock,local,cached)
    manifest,expected=verify_bootstrap(raw,lock)
    with zipfile.ZipFile(apk) as z:
        names=[i.filename[len(PREFIX):] for i in z.infolist() if not i.is_dir() and i.filename.startswith(PREFIX)]
        assert len(names)==len(set(names)) and set(names)==set(expected),"Packaged workout assets differ from pinned compact bootstrap"
        for name,bytes_ in expected.items():assert z.read(PREFIX+name)==bytes_,f"Packaged bootstrap bytes changed: {name}"
        assert not any(name.startswith("media/") for name in names),"Full animation accidentally bundled"
    size=apk.stat().st_size
    assert size<=50_000_000,f"APK exceeds requested 50 MB: {size:,}"
    print(f"Verified compact APK {size:,} bytes; all {len(manifest['entries'])} offline thumbs; zero full artwork files; pinned {len(manifest['packs'])} HTTPS packs.")
if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("apk",type=Path)
    p.add_argument("--lock",type=Path,default=Path(__file__).with_name("workout_release_lock.json"))
    p.add_argument("--bundle",type=Path)
    p.add_argument("--cache-root",type=Path)
    a=p.parse_args();verify(a.apk,read_lock(a.lock),a.bundle,a.cache_root)
