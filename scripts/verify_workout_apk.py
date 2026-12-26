#!/usr/bin/env python3
"""Verify the actual APK, not just generated workout assets, before release."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import zipfile

COMMIT = "02e4fd1a676455a4a7624d8d2d96cb8e2fd59e70"
COUNT = 1157
WEBP_BYTES = 149702044
CATALOG_SHA256 = "a7f5c437213e9c5da15e26324d7b82dec7e6f2d94d8a475485ad3831d961ed77"
LICENSE_SHA256 = "9ba9550ad48438d0836ddab3da480b3b69ffa0aac7b7878b5a0039e7ab429411"
ATTRIBUTION_SHA256 = "c3dd933f2d02c2937395d9ee68aaf47936a38e204a3f444cd9c0fcba5549e6a3"
MANIFEST_PATH = Path(__file__).with_name("workout_media_manifest.json")
PREFIX = "assets/workout/"

if not __debug__:
    raise RuntimeError("Workout integrity verification requires Python assertions enabled")

def sha256(data):
    return hashlib.sha256(data).hexdigest()

def load_manifest():
    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    assert len(manifest) == COUNT
    assert sum(x["size"] for x in manifest.values()) == WEBP_BYTES
    return manifest

def verify_webp(data):
    if len(data) < 12 or data[:4] != b"RIFF" or data[8:12] != b"WEBP" or struct.unpack_from("<I", data, 4)[0] + 8 != len(data):
        return False
    i = 12
    anim = False
    frames = 0
    while i+8 <= len(data):
        kind, n = data[i:i+4], struct.unpack_from("<I", data, i+4)[0]
        if i+8+n > len(data):
            return False
        anim |= kind == b"ANIM"
        frames += kind == b"ANMF"
        i += 8+n+(n%2)
    return i == len(data) and anim and frames >= 2

def verify_media(name, data, manifest):
    expected = manifest.get(name)
    assert expected is not None, f"Unknown pinned animation {name}"
    assert len(data) == expected["size"], f"Size mismatch: {name}"
    assert sha256(data) == expected["sha256"], f"SHA256 mismatch: {name}"
    assert verify_webp(data), f"Missing valid WebP animation: {name}"

def verify_catalog(data, manifest):
    assert sha256(data) == CATALOG_SHA256, "Pinned combined catalog SHA256 mismatch"
    catalog = json.loads(data)
    assert catalog["commit"] == COMMIT and catalog["license"] == "CC-BY-4.0"
    ids = [r["id"] for r in catalog["exercises"]]
    assert len(ids) == len(set(ids)) == COUNT
    assert {f"media/{i}.webp" for i in ids} == set(manifest)

def verify_original_apk(apk):
    manifest = load_manifest()
    with zipfile.ZipFile(apk) as z:
        names = [i.filename for i in z.infolist() if not i.is_dir() and i.filename.startswith(PREFIX)]
        expected = {PREFIX+n for n in manifest} | {PREFIX+"catalog.json",PREFIX+"LICENSE",PREFIX+"attribution.txt"}
        assert len(names) == len(set(names)), "Duplicate APK workout asset entries"
        assert set(names)==expected, ("Unexpected or missing workout assets", sorted(set(names)-expected)[:10], sorted(expected-set(names))[:10])
        verify_catalog(z.read(PREFIX+"catalog.json"),manifest)
        assert sha256(z.read(PREFIX+"LICENSE")) == LICENSE_SHA256, "Missing/modified upstream CC BY license"
        assert sha256(z.read(PREFIX+"attribution.txt")) == ATTRIBUTION_SHA256, "Missing/modified dataset attribution"
        for name in manifest:
            info = z.getinfo(PREFIX+name)
            assert info.compress_type == zipfile.ZIP_STORED, f"Animation unnecessarily ZIP-compressed: {name}"
            assert info.file_size == manifest[name]["size"], f"Unexpected packaged length: {name}"
            verify_media(name,z.read(info),manifest)
    # Prototype bound detects accidental duplication of the entire ~150 MB pack;
    # future 10–20 MB APK / 60–70 MB installed footprint is a separate goal.
    size = apk.stat().st_size
    assert WEBP_BYTES < size <= 200_000_000, f"Unexpected full-catalog APK size: {size:,} bytes"
    print(f"Verified APK contains exactly {COUNT} unmodified multi-frame animations ({WEBP_BYTES:,} bytes), local catalog and license.")
    print(f"APK size: {size:,} bytes ({size/1e6:.2f} MB); no runtime extraction required.")


def animation_info(data):
    assert verify_webp(data),"Invalid animated RIFF"
    i=12;width=height=loop=None;durations=[]
    while i+8<=len(data):
        kind,n=data[i:i+4],struct.unpack_from("<I",data,i+4)[0]
        chunk=data[i+8:i+8+n]
        if kind==b"VP8X":
            assert n==10
            width=int.from_bytes(chunk[4:7],"little")+1
            height=int.from_bytes(chunk[7:10],"little")+1
        elif kind==b"ANIM":
            assert n==6
            loop=int.from_bytes(chunk[4:6],"little")
        elif kind==b"ANMF":
            assert n>=16
            duration=int.from_bytes(chunk[12:15],"little")
            assert duration>0
            durations.append(duration)
        i+=8+n+(n%2)
    assert all(x is not None for x in (width,height,loop))
    assert len(durations)>=2
    return {"width":width,"height":height,"frames":len(durations),"durations":durations,"loop":loop}

def source_attribution(data):
    return (f"Open Exercises Dataset by Laurent Wu, licensed under CC BY 4.0.\n"
            f"https://github.com/laurentwu/open-exercises-dataset\n"
            f"https://creativecommons.org/licenses/by/4.0/\n"
            f"Pinned commit {COMMIT}.\n"
            "English metadata combined for the app. Exercise backgrounds were adapted for light and dark themes; "
            "original exercise frames, playback timing, and loop behavior retained. Original illustrations are used "
            f"unchanged where background treatment is ambiguous. Adapted: {data['themedCount']}; "
            f"original: {data['originalCount']}.\n")

def verify_derivative_manifest(data, original):
    assert data["pipeline"]=="theme-matte-v1" and data["commit"]==COMMIT
    assert isinstance(data["fingerprint"],str) and len(data["fingerprint"])==64
    assert data["sourceCount"]==COUNT and set(data["files"])==set(original)
    entries=data["files"]
    assert data["mediaBytes"]==sum(e["size"] for e in entries.values())
    assert data["themedCount"]==sum(e["mode"]=="themed" for e in entries.values())
    assert data["originalCount"]==sum(e["mode"]=="original" for e in entries.values())
    assert data["themedCount"]+data["originalCount"]==COUNT
    for name,e in entries.items():
        pin=original[name]
        assert e["sourceSha256"]==pin["sha256"] and e["sourceSize"]==pin["size"],f"Source manifest mismatch: {name}"
        assert isinstance(e["sha256"],str) and len(e["sha256"])==64
        assert isinstance(e["size"],int) and e["size"]>0
        assert e["mode"] in ("original","themed")
        if e["mode"]=="original":
            assert (e["sha256"],e["size"])==(pin["sha256"],pin["size"]),f"Fallback is not the pinned original: {name}"
            assert e["reason"]
        else:
            assert e["sha256"]!=pin["sha256"] and e["reason"] is None
            assert e["modifiedAlphaPixels"]>0
            assert 0<=e["opaqueMeanColorError"]<=2.5 and 0<=e["highlightMeanColorError"]<=3.5
        a=e["animation"]
        assert a["frames"]==len(a["durations"])>=2
        assert 0<a["width"]<=8192 and 0<a["height"]<=8192
        assert all(isinstance(t,int) and t>0 for t in a["durations"])

def verify_apk(apk, expected_manifest_path):
    original=load_manifest()
    expected_manifest=expected_manifest_path.read_bytes()
    data=json.loads(expected_manifest)
    verify_derivative_manifest(data,original)
    entries=data["files"]
    with zipfile.ZipFile(apk) as z:
        names=[i.filename for i in z.infolist() if not i.is_dir() and i.filename.startswith(PREFIX)]
        expected={PREFIX+n for n in original}|{PREFIX+"catalog.json",PREFIX+"LICENSE",PREFIX+"attribution.txt",PREFIX+"derivative-manifest.json"}
        assert len(names)==len(set(names)),"Duplicate APK workout asset entries"
        assert set(names)==expected,("Unexpected or missing artwork",sorted(set(names)-expected)[:10],sorted(expected-set(names))[:10])
        # Never trust only the manifest embedded in the APK. Verify the exact
        # independent generated output that was built from pinned originals.
        assert z.read(PREFIX+"derivative-manifest.json")==expected_manifest,"APK derivative manifest differs from independent build output"
        verify_catalog(z.read(PREFIX+"catalog.json"),original)
        assert sha256(z.read(PREFIX+"LICENSE"))==LICENSE_SHA256
        assert z.read(PREFIX+"attribution.txt")==source_attribution(data).encode(),"Modified or missing adaptation disclosure"
        for name,e in entries.items():
            info=z.getinfo(PREFIX+name)
            assert info.compress_type==zipfile.ZIP_STORED,f"Animation ZIP-compressed: {name}"
            raw=z.read(info)
            assert info.file_size==e["size"] and sha256(raw)==e["sha256"],f"Derivative SHA256 mismatch: {name}"
            assert animation_info(raw)==e["animation"],f"Frame sequence or timing differs: {name}"
            if e["mode"]=="original":
                verify_media(name,raw,original)
    size=apk.stat().st_size
    assert data["mediaBytes"]<size<=data["mediaBytes"]+50_000_000,f"Unexpected full catalog APK size: {size:,} bytes"
    print(f"Verified {COUNT} exact packaged animations: {data['themedCount']} adapted, {data['originalCount']} pinned originals.")
    print(f"Verified source catalog, independent derivative SHA256/timing manifest, CC BY license and adaptation disclosure.")
    print(f"APK size: {size:,} bytes ({size/1e6:.2f} MB), animation bytes {data['mediaBytes']:,}; one asset per exercise, no runtime extraction.")

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("apk",type=Path)
    parser.add_argument("--derivative-manifest",type=Path,required=True,help="independently generated and verified manifest from the Gradle asset preparation output")
    args=parser.parse_args()
    verify_apk(args.apk,args.derivative_manifest)
