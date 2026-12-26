#!/usr/bin/env python3
"""Independently verify the live immutable public workout release before building/signing.

No tokens, private health data or local/cache override are used. A missing/draft release
or any checksum/index/member/format mismatch blocks the next candidate.
"""
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
import argparse
import json
import tempfile
import urllib.request
from prepare_cloud_workout_assets import REPO, PACK, MAX_PACK, Redirect, allowed, get_bootstrap, read_lock, verify_bootstrap
from create_workout_release import verify_release_assets
from verify_workout_apk import sha256


def verify_published(lock):
    # Deliberately fetch from live public HTTPS, even if a build cache exists.
    bootstrap=get_bootstrap(lock)
    manifest,files=verify_bootstrap(bootstrap,lock)
    with tempfile.TemporaryDirectory(prefix="fittrack-public-release-verification-") as folder:
        out=Path(folder)
        def fetch(item):
            name,meta=item
            assert PACK.fullmatch(name) and 0<meta["size"]<=MAX_PACK
            url=f"https://github.com/{REPO}/releases/download/{lock['releaseTag']}/{name}"
            req=urllib.request.Request(url,headers={"Accept-Encoding":"identity","User-Agent":"FitTrack-Release-Verification"})
            with urllib.request.build_opener(Redirect()).open(req,timeout=45) as res:
                assert allowed(res.geturl()) and res.status==200
                payload=res.read(meta["size"]+1)
            assert len(payload)==meta["size"] and sha256(payload)==meta["sha256"],"Published media pack checksum mismatch: "+name
            (out/name).write_bytes(payload)
            return name
        with ThreadPoolExecutor(max_workers=6) as pool:
            for name in pool.map(fetch,sorted(manifest["packs"].items())):
                print("Verified published pack:",name,flush=True)
        # Independently interpret the stored ZIP directory and exact byte ranges,
        # verify every asset hash and animation frame/timing/geometry metadata.
        verify_release_assets(out,manifest,json.loads(files["derivative-manifest.json"]))
    print(f"Verified public release {lock['releaseTag']}: {len(manifest['packs'])} packs; {len(manifest['entries'])} animated assets.")


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--lock",type=Path,default=Path(__file__).with_name("workout_release_lock.json"))
    args=parser.parse_args()
    verify_published(read_lock(args.lock))
