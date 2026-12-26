#!/usr/bin/env python3
"""Create/check the exact allowlisted public release assets; no broad glob upload."""
from pathlib import Path
import argparse,hashlib,json,re
from prepare_cloud_workout_assets import read_lock,verify_bootstrap

def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()

def expected_assets(folder,lock):
    manifest,_=verify_bootstrap((folder/"workout-bootstrap.zip").read_bytes(),lock)
    expected={"workout-bootstrap.zip","media-release.json","LICENSE.txt","ATTRIBUTION.txt"}|set(manifest["packs"])
    assert len(manifest["packs"])==43 and len(expected)==47
    assert set(p.name for p in folder.iterdir() if p.is_file()) in (expected,expected|{"SHA256SUMS.txt"})
    assert not any(p.is_dir() for p in folder.iterdir())
    for name,p in manifest["packs"].items():
        f=folder/name;assert f.stat().st_size==p["size"] and sha(f)==p["sha256"]
    assert sha(folder/"media-release.json")==lock["manifestSha256"]
    # The public license and attribution are exact copies from pinned bootstrap.
    import zipfile
    with zipfile.ZipFile(folder/"workout-bootstrap.zip") as z:
        assert (folder/"LICENSE.txt").read_bytes()==z.read("LICENSE")
        assert (folder/"ATTRIBUTION.txt").read_bytes()==z.read("attribution.txt")
    return {n:{"size":(folder/n).stat().st_size,"digest":"sha256:"+sha(folder/n)} for n in sorted(expected)}

if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("--folder",type=Path,required=True)
    p.add_argument("--lock",type=Path,default=Path(__file__).with_name("workout_release_lock.json"))
    p.add_argument("--remote-assets",type=Path,help="GitHub REST release assets metadata JSON")
    a=p.parse_args();assets=expected_assets(a.folder,read_lock(a.lock))
    checksums="".join(f"{v['digest'][7:]}  {n}\n" for n,v in assets.items())
    c=a.folder/"SHA256SUMS.txt"
    if a.remote_assets:
        assert c.read_text()==checksums
        assets[c.name]={"size":c.stat().st_size,"digest":"sha256:"+sha(c)}
        remote=json.loads(a.remote_assets.read_text())
        by_name={r["name"]:r for r in remote}
        assert len(remote)==len(by_name)==len(assets) and set(by_name)==set(assets),"Draft asset names differ from exact allowlist"
        for n,e in assets.items():
            row=by_name[n]
            assert row.get("state")=="uploaded" and row["size"]==e["size"] and row.get("digest")==e["digest"],f"Remote asset digest/size mismatch: {n}"
        print(f"All {len(assets)} uploaded draft assets match expected SHA256 and sizes.")
    else:
        c.write_text(checksums)
        print(f"Verified exact {len(assets)} public assets plus SHA256SUMS.txt; total source pack bytes {sum(v['size'] for v in assets.values()):,}.")
